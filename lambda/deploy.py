import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlparse
from urllib.request import urlopen

from package import validate_config


class DeploymentError(RuntimeError):
    pass


class AwsError(DeploymentError):
    def __init__(self, code, operation="operation"):
        super().__init__(f"AWS {operation} failed ({code})")
        self.code = code


def aws(*arguments):
    # CLI 오류 원문과 JSON에는 내부 설정이 담길 수 있어 로그로 전달하지 않는다.
    environment = {
        key: value
        for key, value in os.environ.items()
        if key != "APPLICATION_LAMBDA_YML"
    }
    result = subprocess.run(
        ["aws", *arguments, "--output", "json", "--no-cli-pager"],
        capture_output=True,
        text=True,
        env=environment,
        check=False,
    )
    if result.returncode:
        match = re.search(r"\(([A-Za-z0-9]+)\) when calling", result.stderr)
        raise AwsError(match.group(1) if match else "CliError", " ".join(arguments[:2]))
    return json.loads(result.stdout) if result.stdout.strip() else {}


def optional_aws(*arguments):
    try:
        return aws(*arguments)
    except AwsError as exception:
        if exception.code != "ResourceNotFoundException":
            raise
        return None


def sha256(path):
    return base64.b64encode(hashlib.sha256(path.read_bytes()).digest()).decode()


def deployment_target(function_name, api_url):
    # 함수명과 Gateway 주소를 dev로 제한해 운영 함수나 다른 리전으로 배포하지 않는다.
    if not re.fullmatch(r"proov-dev-[a-z0-9-]+", function_name):
        raise DeploymentError("Use a proov-dev-* function")
    endpoint = urlparse(api_url)
    region = os.environ.get("AWS_REGION", "")
    if (
        endpoint.scheme != "https"
        or endpoint.query
        or endpoint.fragment
        or not re.fullmatch(
            r"[a-z0-9]+\.execute-api\." + re.escape(region) + r"\.amazonaws\.com",
            endpoint.netloc,
        )
        or not re.fullmatch(r"(?:/[A-Za-z0-9_-]+)?/?", endpoint.path)
    ):
        raise DeploymentError(
            "Use the HTTP API execute-api HTTPS endpoint in AWS_REGION"
        )
    return {"FunctionName": function_name, "ApiEndpoint": api_url.rstrip("/")}


def publish_layers(function_name, directory, names):
    # 같은 의존성 ZIP은 해시가 일치하는 레이어 버전을 재사용한다.
    layers = []
    for index, filename in enumerate(names, start=1):
        path = directory / filename
        digest = sha256(path)
        name = f"{function_name}-dependencies-{index}"
        versions = aws("lambda", "list-layer-versions", "--layer-name", name).get(
            "LayerVersions", []
        )
        existing = next(
            (
                item
                for item in versions
                if item.get("Description") == f"sha256:{digest}"
            ),
            None,
        )
        if existing:
            metadata = aws(
                "lambda",
                "get-layer-version",
                "--layer-name",
                name,
                "--version-number",
                str(existing["Version"]),
            )
            if metadata["Content"]["CodeSha256"] != digest:
                raise DeploymentError("Existing dependency layer checksum differs")
            layers.append(existing["LayerVersionArn"])
        else:
            layer = aws(
                "lambda",
                "publish-layer-version",
                "--layer-name",
                name,
                "--description",
                f"sha256:{digest}",
                "--compatible-runtimes",
                "java21",
                "--compatible-architectures",
                "x86_64",
                "--zip-file",
                f"fileb://{path}",
            )
            layers.append(layer["LayerVersionArn"])
    return layers


def assert_managed_function(configuration):
    function_arn = ":".join(configuration["FunctionArn"].split(":")[:7])
    tags = aws("lambda", "list-tags", "--resource", function_arn)["Tags"]
    if tags.get("Environment") != "dev":
        raise DeploymentError(
            "Refusing to change an unmanaged function or another environment"
        )
    if configuration.get("PackageType") != "Zip" or configuration.get(
        "Architectures"
    ) != ["x86_64"]:
        raise DeploymentError("Use a dedicated x86_64 ZIP function for this deployment")
    if configuration.get("Runtime") != "java21":
        raise DeploymentError("Create the dev function with the Java 21 runtime")


def publish_function(
    target, directory, revision, temporary, memory_mb=3008, timeout_seconds=28
):
    if not 128 <= memory_mb <= 10240 or not 1 <= timeout_seconds < 30:
        raise DeploymentError(
            "Use 128-10240 MB and a timeout below the HTTP API 30-second limit"
        )
    name = target["FunctionName"]
    manifest = json.loads((directory / "manifest.json").read_text())
    current = optional_aws(
        "lambda", "get-function-configuration", "--function-name", name
    )
    if not current:
        raise DeploymentError(
            "Create the dev Lambda function before running this deployment"
        )
    aws("lambda", "wait", "function-updated-v2", "--function-name", name)
    current = aws("lambda", "get-function-configuration", "--function-name", name)
    assert_managed_function(current)
    environment = current.get("Environment", {})
    if environment.get("Error"):
        raise DeploymentError("Existing Lambda environment variables could not be read")
    # 이전 배포가 환경 변수에 넣던 풀 설정을 제거해 application-lambda.yml 값을 사용한다.
    legacy_overrides = {
        "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE",
        "SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE",
        "MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS",
    }
    existing_variables = {
        key: value
        for key, value in environment.get("Variables", {}).items()
        if key not in legacy_overrides
    }
    if any(
        key.startswith(("SPRING_DATASOURCE_", "PROOV_JWT_"))
        for key in existing_variables
    ) or set(existing_variables) & {
        "SPRING_APPLICATION_JSON",
        "SPRING_CONFIG_LOCATION",
        "SPRING_CONFIG_IMPORT",
        "SPRING_JPA_HIBERNATE_DDL_AUTO",
    }:
        raise DeploymentError(
            "Move datasource/JWT overrides to APPLICATION_LAMBDA_YML before deployment"
        )

    # 이 배포가 관리하는 의존성 레이어만 교체하고 운영자가 추가한 확장 레이어는 보존한다.
    managed_prefix = (
        ":".join(current["FunctionArn"].split(":")[:5]) + f":layer:{name}-dependencies-"
    )
    external_layers = [
        layer["Arn"]
        for layer in current.get("Layers", [])
        if not layer["Arn"].startswith(managed_prefix)
    ]
    if len(external_layers) + len(manifest["layers"]) > 5:
        raise DeploymentError(
            "Existing extensions and application dependencies exceed five Lambda layers"
        )
    layers = external_layers + publish_layers(name, directory, manifest["layers"])
    configuration = {
        "FunctionName": name,
        "Runtime": "java21",
        "Handler": "proov.lambda.LambdaHandler::handleRequest",
        "MemorySize": memory_mb,
        "Timeout": timeout_seconds,
        "Description": f"Git commit {revision}",
        "Environment": {
            "Variables": {
                **existing_variables,
                "SPRING_PROFILES_ACTIVE": "lambda",
                "SPRING_CONFIG_ADDITIONAL_LOCATION": "file:/var/task/config/application-lambda.yml",
                "PROOV_CONFIG_IMPORT": "",
                "JAVA_TOOL_OPTIONS": existing_variables.get(
                    "JAVA_TOOL_OPTIONS",
                    "-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError -Duser.timezone=UTC",
                ),
            }
        },
        "Layers": layers,
        # 현재 TSID 발급기의 복원 후 유일성을 검증하기 전에는 스냅샷 복제를 사용하지 않는다.
        "SnapStart": {"ApplyOn": "None"},
    }
    config_file = temporary / "function.json"
    configuration["RevisionId"] = current["RevisionId"]
    config_file.write_text(json.dumps(configuration))
    aws(
        "lambda",
        "update-function-configuration",
        "--cli-input-json",
        f"file://{config_file}",
    )
    configured = settled_function(name)
    assert_deployment_configuration(configured, configuration)
    aws(
        "lambda",
        "update-function-code",
        "--function-name",
        name,
        "--revision-id",
        configured["RevisionId"],
        "--zip-file",
        f"fileb://{directory / manifest['function']}",
    )
    uploaded = settled_function(name)
    assert_deployment_configuration(uploaded, configuration)
    if uploaded.get("CodeSha256") != sha256(directory / manifest["function"]):
        raise DeploymentError("Uploaded function checksum differs")
    version = aws(
        "lambda",
        "publish-version",
        "--function-name",
        name,
        "--revision-id",
        uploaded["RevisionId"],
        "--code-sha256",
        uploaded["CodeSha256"],
        "--description",
        f"Git commit {revision}",
    )
    return version["Version"]


def settled_function(name):
    # Lambda는 비동기 갱신이 끝날 때 RevisionId를 한 번 더 바꾼다. 갱신 요청의 응답 값으로 다음 단계를
    # 조건부 실행하면 PreconditionFailed가 나므로, 갱신 완료를 기다린 뒤 다시 읽은 값을 사용한다.
    aws("lambda", "wait", "function-updated-v2", "--function-name", name)
    return aws("lambda", "get-function-configuration", "--function-name", name)


def assert_deployment_configuration(actual, expected):
    # 콘솔 등에서 바뀐 실행 설정을 이번 커밋의 코드와 섞어 게시하지 않는다.
    scalar_keys = ("Runtime", "Handler", "MemorySize", "Timeout", "Description")
    environment = actual.get("Environment", {})
    if (
        any(actual.get(key) != expected[key] for key in scalar_keys)
        or environment.get("Error")
        or environment.get("Variables", {}) != expected["Environment"]["Variables"]
        or [layer["Arn"] for layer in actual.get("Layers", [])] != expected["Layers"]
        or actual.get("SnapStart", {}).get("ApplyOn")
        != expected["SnapStart"]["ApplyOn"]
    ):
        raise DeploymentError("Lambda configuration was changed by another update")


def smoke_version(name, version, temporary):
    # 별칭을 바꾸기 전에 새 버전을 직접 호출해 DB 연결과 기존 인증 필터를 확인한다.
    for path, expected in (("/actuator/health", 200), ("/api/v1/users/me", 401)):
        event = {
            "version": "2.0",
            "routeKey": "$default",
            "rawPath": path,
            "rawQueryString": "",
            "headers": {"host": "localhost", "x-forwarded-proto": "https"},
            "isBase64Encoded": False,
            "requestContext": {
                "accountId": "000000000000",
                "apiId": "smoke",
                "domainName": "localhost",
                "requestId": "deployment-smoke",
                "stage": "$default",
                "timeEpoch": 0,
                "http": {
                    "method": "GET",
                    "path": path,
                    "protocol": "HTTP/1.1",
                    "sourceIp": "127.0.0.1",
                    "userAgent": "deployment-smoke",
                },
            },
        }
        event_file, response_file = (
            temporary / "event.json",
            temporary / "response.json",
        )
        event_file.write_text(json.dumps(event))
        invocation = aws(
            "lambda",
            "invoke",
            "--function-name",
            name,
            "--qualifier",
            version,
            "--cli-binary-format",
            "raw-in-base64-out",
            "--payload",
            f"fileb://{event_file}",
            str(response_file),
        )
        if invocation.get("FunctionError"):
            raise DeploymentError("New Lambda version failed the smoke test")
        if invocation.get("ExecutedVersion") != version:
            raise DeploymentError("Lambda smoke test executed an unexpected version")
        response = json.loads(response_file.read_text())
        if response.get("statusCode") != expected:
            raise DeploymentError(
                "New Lambda version failed health or authentication checks"
            )
        if path == "/actuator/health":
            body = response["body"]
            if response.get("isBase64Encoded"):
                body = base64.b64decode(body).decode()
            if json.loads(body).get("status") != "UP":
                raise DeploymentError("New Lambda version cannot reach PostgreSQL")


def switch_alias(name, version, previous):
    arguments = [
        "lambda",
        "update-alias" if previous else "create-alias",
        "--function-name",
        name,
        "--name",
        "dev",
        "--function-version",
        version,
    ]
    if previous:
        arguments.extend(
            [
                "--revision-id",
                previous["RevisionId"],
                "--routing-config",
                '{"AdditionalVersionWeights":{}}',
            ]
        )
    return aws(*arguments)


def smoke_api(endpoint, expected_function, expected_version):
    # 요청이나 DB 오류의 상세 본문은 배포 로그에 출력하지 않는다.
    for attempt in range(6):
        try:
            with urlopen(endpoint + "/actuator/health", timeout=30) as response:
                if (
                    response.status == 200
                    and response.headers.get("X-Proov-Lambda-Function")
                    == expected_function
                    and response.headers.get("X-Proov-Lambda-Version")
                    == expected_version
                    and json.load(response).get("status") == "UP"
                ):
                    return
        except (OSError, ValueError):
            pass
        if attempt < 5:
            time.sleep(5)
    raise DeploymentError("API Gateway health check failed")


def activate(target, version, temporary):
    name = target["FunctionName"]
    previous = optional_aws(
        "lambda", "get-alias", "--function-name", name, "--name", "dev"
    )
    smoke_version(name, version, temporary)
    alias = switch_alias(name, version, previous)
    try:
        # 실제 공개 주소도 같은 함수와 버전을 호출해야 배포 성공으로 본다.
        smoke_api(target["ApiEndpoint"], name, version)
    except Exception:
        # 다른 배포가 별칭을 바꾸지 않은 경우에만 복구한다. 이전 버전의 코드와 설정을 함께 되돌린다.
        current = aws("lambda", "get-alias", "--function-name", name, "--name", "dev")
        if current["RevisionId"] == alias["RevisionId"]:
            if previous:
                switch_alias(name, previous["FunctionVersion"], current)
            else:
                aws("lambda", "delete-alias", "--function-name", name, "--name", "dev")
        raise


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--function-name", required=True)
    parser.add_argument("--api-url", required=True)
    parser.add_argument("--directory", type=Path)
    parser.add_argument("--revision", required=True)
    parser.add_argument("--rollback-version", default="")
    parser.add_argument("--memory-mb", type=int, default=3008)
    parser.add_argument("--timeout-seconds", type=int, default=28)
    args = parser.parse_args()
    os.umask(0o077)
    try:
        if not re.fullmatch(r"[0-9a-f]{40}", args.revision):
            raise DeploymentError("A full Git commit SHA is required")
        target = deployment_target(args.function_name, args.api_url)
        with tempfile.TemporaryDirectory(prefix="proov-dev-") as temporary_path:
            temporary = Path(temporary_path)
            if args.rollback_version:
                if not re.fullmatch(r"[1-9][0-9]*", args.rollback_version):
                    raise DeploymentError("Use a published numeric Lambda version")
                version = args.rollback_version
                configuration = aws(
                    "lambda",
                    "get-function-configuration",
                    "--function-name",
                    target["FunctionName"],
                    "--qualifier",
                    version,
                )
                assert_managed_function(configuration)
            else:
                validate_config(os.environ.get("APPLICATION_LAMBDA_YML", ""))
                version = publish_function(
                    target,
                    args.directory,
                    args.revision,
                    temporary,
                    args.memory_mb,
                    args.timeout_seconds,
                )
            activate(target, version, temporary)
        print(f"Deployed dev Lambda version {version}: {target['ApiEndpoint']}")
        summary = os.environ.get("GITHUB_STEP_SUMMARY")
        if summary:
            with open(summary, "a") as report:
                report.write(
                    f"Dev Lambda `{target['FunctionName']}:{version}`\n\n{target['ApiEndpoint']}\n"
                )
        return 0
    except DeploymentError as exception:
        print(f"Dev deployment failed: {exception}", file=sys.stderr)
        return 1
    except (ValueError, OSError, KeyError, TypeError):
        print(
            "Dev deployment failed. Check Lambda configuration, AWS permissions and RDS connectivity.",
            file=sys.stderr,
        )
        return 1


if __name__ == "__main__":
    sys.exit(main())
