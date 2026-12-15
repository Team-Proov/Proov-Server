import argparse
import json
import os
from pathlib import Path
import sys
from urllib.parse import parse_qs, urlparse
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

import yaml

UPLOAD_LIMIT = 40 * 1024 * 1024  # API의 50MB 제한보다 여유 있게 나눈다.
TOTAL_LIMIT = 250 * 1024 * 1024
LAYER_LIMIT = 5


class ConfigError(ValueError):
    pass


class UniqueKeyLoader(yaml.SafeLoader):
    def construct_mapping(self, node, deep=False):
        mapping = {}
        for key_node, value_node in node.value:
            key = self.construct_object(key_node, deep=deep)
            if not isinstance(key, str) or key in mapping:
                raise ConfigError("YML key must be a unique string")
            mapping[key] = self.construct_object(value_node, deep=deep)
        return mapping


def validate_config(content):
    # 파서 오류에는 설정 원문이 포함될 수 있으므로 호출부에서도 예외 상세를 출력하지 않는다.
    if not content or len(content.encode()) > 48 * 1024 or "${" in content:
        raise ConfigError(
            "APPLICATION_LAMBDA_YML must be self-contained and at most 48KB"
        )
    try:
        config = yaml.load(content, Loader=UniqueKeyLoader)
    except yaml.YAMLError:
        raise ConfigError("Invalid YML syntax") from None
    try:
        spring = config["spring"]
        datasource = spring["datasource"]
        jwt_secret = config["proov"]["jwt"]["secret"]
        jdbc_url = datasource["url"]
        valid = all(
            isinstance(datasource[key], str) and datasource[key].strip()
            for key in ("url", "username", "password")
        )
        valid = valid and isinstance(jwt_secret, str) and len(jwt_secret.encode()) >= 32
        valid = valid and not jwt_secret.startswith("REPLACE_")
        valid = valid and not any(
            datasource[key].startswith("YOUR_") for key in ("username", "password")
        )
        valid = valid and spring["jpa"]["hibernate"]["ddl-auto"] == "validate"
        valid = valid and "config" not in spring and "profiles" not in spring
        if not valid or not jdbc_url.startswith("jdbc:postgresql://"):
            raise ConfigError("Invalid dev configuration")
        connection = urlparse(jdbc_url.removeprefix("jdbc:"))
        options = parse_qs(connection.query)
        bounded_timeouts = all(
            len(options.get(name, [])) == 1
            and options[name][0].isdigit()
            and int(options[name][0]) > 0
            for name in ("connectTimeout", "socketTimeout")
        )
        if (
            options.get("sslmode") != ["verify-full"]
            or options.get("sslrootcert") != ["/var/task/config/rds-ca.pem"]
            or not bounded_timeouts
            or connection.username
            or connection.password
            or not connection.hostname
            or connection.port != 5432
        ):
            raise ConfigError(
                "Use TLS verification and bounded connection/read timeouts for RDS"
            )
    except (KeyError, TypeError, AttributeError, ValueError) as exception:
        raise ConfigError("Invalid dev configuration") from exception
    return config


def write_zip(path, entries):
    with ZipFile(path, "w", compression=ZIP_DEFLATED, compresslevel=6) as archive:
        for name, data in sorted(entries):
            info = ZipInfo(name, date_time=(2020, 1, 1, 0, 0, 0))
            info.compress_type = ZIP_DEFLATED
            info.external_attr = 0o100644 << 16
            archive.writestr(info, data)
    if path.stat().st_size > UPLOAD_LIMIT:
        raise ValueError("A Lambda upload exceeds the direct upload budget")


def package(staging, output, config_content=None, certificate=None):
    application = staging / "application"
    libraries = sorted((staging / "lib").glob("*.jar"))
    if (
        not (application / "proov/lambda/LambdaHandler.class").is_file()
        or not libraries
    ):
        raise ValueError("Run ./gradlew prepareLambda first")
    # 로컬에 둔 실제 설정이 빌드 산출물에 섞였으면 비밀값 없는 CI 검사에서도 중단한다.
    private_files = {"application-lambda.yml"}
    if any(
        path.is_file() and path.name in private_files for path in application.rglob("*")
    ):
        raise ConfigError(
            "Remove private application configuration from build resources"
        )
    output.mkdir(parents=True, exist_ok=False)
    entries = [
        (path.relative_to(application).as_posix(), path.read_bytes())
        for path in application.rglob("*")
        if path.is_file()
    ]
    if config_content is not None:
        validate_config(config_content)
        if not certificate or b"BEGIN CERTIFICATE" not in certificate:
            raise ValueError("RDS certificate bundle is missing")
        # Secret은 앱 빌드가 끝난 뒤 업로드할 함수 ZIP에만 넣는다. 의존성 레이어에는 넣지 않는다.
        entries.extend(
            [
                ("config/application-lambda.yml", config_content.encode()),
                ("config/rds-ca.pem", certificate),
            ]
        )
    write_zip(output / "function.zip", entries)
    total = sum(len(data) for _, data in entries)
    batch, size, layers = [], 0, []
    for library in libraries:
        data = library.read_bytes()
        if size + len(data) > UPLOAD_LIMIT - 65536 and batch:
            layers.append(batch)
            batch, size = [], 0
        batch.append((f"java/lib/{library.name}", data))
        size += len(data)
        total += len(data)
    if batch:
        layers.append(batch)
    if len(layers) > LAYER_LIMIT or total > TOTAL_LIMIT:
        raise ValueError("Lambda exceeds five layers or the 250MB expanded size limit")
    for index, layer in enumerate(layers, start=1):
        write_zip(output / f"dependencies-{index}.zip", layer)
    manifest = {
        "function": "function.zip",
        "layers": [f"dependencies-{index}.zip" for index in range(1, len(layers) + 1)],
        "expandedBytes": total,
    }
    (output / "manifest.json").write_text(json.dumps(manifest) + "\n")
    return manifest


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--staging", type=Path, default=Path("build/lambda/staging"))
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--with-config", action="store_true")
    parser.add_argument("--certificate", type=Path)
    args = parser.parse_args()
    os.umask(0o077)
    try:
        config = os.environ.get("APPLICATION_LAMBDA_YML") if args.with_config else None
        if args.with_config and config is None:
            raise ConfigError("APPLICATION_LAMBDA_YML is required")
        manifest = package(
            args.staging,
            args.output,
            config,
            args.certificate.read_bytes() if args.certificate else None,
        )
    except (ValueError, yaml.YAMLError, OSError):
        # YAML 오류의 문제 행이나 비밀번호를 Actions 로그로 내보내지 않는다.
        print(
            "Lambda packaging failed. Check input configuration, certificate and package size.",
            file=sys.stderr,
        )
        return 1
    print(
        f"Lambda package ready: {len(manifest['layers'])} layers, {manifest['expandedBytes']} expanded bytes"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
