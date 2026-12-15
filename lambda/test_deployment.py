import contextlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile
import yaml

import deploy
import package as packaging

CONFIG = """
spring:
  datasource:
    url: jdbc:postgresql://dev.example:5432/proov?sslmode=verify-full&sslrootcert=/var/task/config/rds-ca.pem&connectTimeout=3&socketTimeout=10
    username: dev_user
    password: unit-test-password
  jpa:
    hibernate:
      ddl-auto: validate
proov:
  jwt:
    secret: unit-test-secret-with-at-least-32-bytes
"""
TARGET = {
    "FunctionName": "proov-dev-api",
    "ApiEndpoint": "https://testapi.execute-api.ap-northeast-2.amazonaws.com",
}
ALIAS = {
    "RevisionId": "new-alias",
    "AliasArn": "arn:aws:lambda:ap-northeast-2:123456789012:function:proov-dev-api:dev",
    "FunctionVersion": "7",
}
PREVIOUS = {**ALIAS, "RevisionId": "old-alias", "FunctionVersion": "6"}


class ConfigTest(unittest.TestCase):
    def test_lambda_example_checks_writable_temporary_storage(self):
        example = yaml.safe_load(
            (Path(__file__).parent / "application-lambda.example.yml").read_text()
        )

        self.assertEqual("/tmp", example["management"]["health"]["diskspace"]["path"])
        self.assertEqual(
            "never", example["management"]["endpoint"]["health"]["show-details"]
        )

    def test_whole_yaml_requires_tls_credentials_and_validate_schema(self):
        self.assertEqual(
            "dev_user",
            packaging.validate_config(CONFIG)["spring"]["datasource"]["username"],
        )
        for content in (
            CONFIG.replace("verify-full", "disable"),
            CONFIG.replace("ddl-auto: validate", "ddl-auto: create-drop"),
            CONFIG.replace("unit-test-password", "${DB_PASSWORD}"),
            CONFIG.replace("unit-test-secret-with-at-least-32-bytes", "short"),
            CONFIG.replace("connectTimeout=3", "connectTimeout=0"),
            CONFIG + "spring: {}\n",
            CONFIG + "invalid: [private-secret",
        ):
            with self.subTest(content_length=len(content)), self.assertRaises(
                packaging.ConfigError
            ):
                packaging.validate_config(content)

    def test_yaml_syntax_failure_does_not_expose_the_problem_line(self):
        with self.assertRaises(packaging.ConfigError) as failure:
            packaging.validate_config(CONFIG + "password: [private-secret\n")
        self.assertNotIn("private-secret", str(failure.exception))

    def test_connection_timeouts_and_application_settings_are_configurable(self):
        content = CONFIG.replace("connectTimeout=3", "connectTimeout=5").replace(
            "socketTimeout=10", "socketTimeout=15"
        )
        content = content.replace(
            "    username:",
            "    hikari:\n      maximum-pool-size: 4\n      minimum-idle: 1\n    username:",
        )

        settings = packaging.validate_config(content)

        self.assertEqual(
            4, settings["spring"]["datasource"]["hikari"]["maximum-pool-size"]
        )


class PackagingTest(unittest.TestCase):
    def make_staging(self, directory):
        staging = directory / "staging"
        (staging / "application/proov/lambda").mkdir(parents=True)
        (staging / "application/proov/lambda/LambdaHandler.class").write_bytes(
            b"test-class"
        )
        (staging / "lib").mkdir()
        (staging / "lib/dependency.jar").write_bytes(b"dependency")
        return staging

    def test_config_is_only_in_the_private_function_zip_not_dependency_layers(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            staging = self.make_staging(root)
            manifest = packaging.package(
                staging,
                root / "package",
                CONFIG,
                b"-----BEGIN CERTIFICATE-----\nunit-test",
            )
            with ZipFile(root / "package/function.zip") as archive:
                self.assertEqual(
                    CONFIG.encode(), archive.read("config/application-lambda.yml")
                )
                self.assertIn("proov/lambda/LambdaHandler.class", archive.namelist())
            with ZipFile(root / "package" / manifest["layers"][0]) as archive:
                self.assertEqual(["java/lib/dependency.jar"], archive.namelist())
            self.assertFalse(
                (staging / "application/config/application-lambda.yml").exists()
            )

    def test_secret_free_ci_packages_are_deterministic(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            staging = self.make_staging(root)
            packaging.package(staging, root / "first")
            packaging.package(staging, root / "second")
            for name in ("function.zip", "dependencies-1.zip"):
                self.assertEqual(
                    (root / "first" / name).read_bytes(),
                    (root / "second" / name).read_bytes(),
                )
            with ZipFile(root / "first/function.zip") as archive:
                self.assertNotIn("config/application-lambda.yml", archive.namelist())

    def test_expanded_size_and_layer_count_are_bounded(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            staging = self.make_staging(root)
            with patch.object(packaging, "TOTAL_LIMIT", 1), self.assertRaises(
                ValueError
            ):
                packaging.package(staging, root / "too-large")
            with patch.object(packaging, "LAYER_LIMIT", 0), self.assertRaises(
                ValueError
            ):
                packaging.package(staging, root / "too-many")

    def test_private_config_in_build_resources_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            staging = self.make_staging(root)
            private_file = staging / "application" / "application-lambda.yml"
            private_file.write_text("private-secret")
            with self.assertRaises(packaging.ConfigError):
                packaging.package(staging, root / "private")
            private_file.unlink()
            # 비밀값이 없는 prod 설정은 서버 이미지와 같은 리소스이므로 패키징을 막지 않는다.
            (staging / "application" / "application-prod.yml").write_text(
                "springdoc:\n  api-docs:\n    enabled: false\n"
            )
            packaging.package(staging, root / "prod")


class DeploymentTest(unittest.TestCase):
    def test_new_version_failure_never_switches_the_live_alias(self):
        with patch.object(deploy, "optional_aws", return_value=PREVIOUS), patch.object(
            deploy, "smoke_version", side_effect=deploy.DeploymentError("unhealthy")
        ), patch.object(deploy, "switch_alias") as switch:
            with self.assertRaises(deploy.DeploymentError):
                deploy.activate(TARGET, "7", Path("/unused"))
            switch.assert_not_called()

    def test_api_failure_restores_the_previous_version_with_compare_and_swap(self):
        with patch.object(deploy, "optional_aws", return_value=PREVIOUS), patch.object(
            deploy, "smoke_version"
        ), patch.object(
            deploy, "switch_alias", return_value=ALIAS
        ) as switch, patch.object(
            deploy, "smoke_api", side_effect=deploy.DeploymentError("unhealthy")
        ), patch.object(
            deploy, "aws", return_value=ALIAS
        ):
            with self.assertRaises(deploy.DeploymentError):
                deploy.activate(TARGET, "7", Path("/unused"))
            self.assertEqual(2, switch.call_count)
            switch.assert_called_with("proov-dev-api", "6", ALIAS)

    def test_rollback_does_not_overwrite_an_alias_changed_by_another_deployer(self):
        with patch.object(deploy, "optional_aws", return_value=PREVIOUS), patch.object(
            deploy, "smoke_version"
        ), patch.object(
            deploy, "switch_alias", return_value=ALIAS
        ) as switch, patch.object(
            deploy, "smoke_api", side_effect=deploy.DeploymentError("unhealthy")
        ), patch.object(
            deploy, "aws", return_value={**ALIAS, "RevisionId": "another-deployment"}
        ):
            with self.assertRaises(deploy.DeploymentError):
                deploy.activate(TARGET, "7", Path("/unused"))
            self.assertEqual(1, switch.call_count)

    def test_failed_first_deployment_removes_the_new_alias(self):
        with patch.object(deploy, "optional_aws", return_value=None), patch.object(
            deploy, "smoke_version"
        ), patch.object(deploy, "switch_alias", return_value=ALIAS), patch.object(
            deploy, "smoke_api", side_effect=deploy.DeploymentError("unhealthy")
        ), patch.object(
            deploy, "aws", return_value=ALIAS
        ) as aws:
            with self.assertRaises(deploy.DeploymentError):
                deploy.activate(TARGET, "7", Path("/unused"))
            aws.assert_called_with(
                "lambda",
                "delete-alias",
                "--function-name",
                "proov-dev-api",
                "--name",
                "dev",
            )

    def test_prod_function_is_rejected(self):
        with patch.object(
            deploy, "aws", return_value={"Tags": {"Environment": "prod"}}
        ):
            with self.assertRaises(deploy.DeploymentError):
                deploy.assert_managed_function({"FunctionArn": ALIAS["AliasArn"]})

    def test_cli_does_not_receive_yaml_and_does_not_log_error_details(self):
        result = subprocess.CompletedProcess(
            [],
            1,
            "",
            "An error occurred (AccessDeniedException) when calling X: private-secret",
        )
        with patch.dict(
            deploy.os.environ, {"APPLICATION_LAMBDA_YML": "private-secret"}
        ), patch.object(deploy.subprocess, "run", return_value=result) as run:
            with self.assertRaises(deploy.AwsError) as failure:
                deploy.aws("lambda", "get-function")
            self.assertNotIn("APPLICATION_LAMBDA_YML", run.call_args.kwargs["env"])
            self.assertNotIn("private-secret", str(failure.exception))

    def test_layer_checksum_must_match_before_reuse(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            layer = directory / "dependencies-1.zip"
            layer.write_bytes(b"layer")
            checksum = deploy.sha256(layer)
            versions = {
                "LayerVersions": [
                    {
                        "Version": 1,
                        "Description": f"sha256:{checksum}",
                        "LayerVersionArn": "layer:1",
                    }
                ]
            }
            with patch.object(
                deploy,
                "aws",
                side_effect=[versions, {"Content": {"CodeSha256": checksum}}],
            ):
                self.assertEqual(
                    ["layer:1"],
                    deploy.publish_layers("proov-dev-api", directory, [layer.name]),
                )
            with patch.object(
                deploy,
                "aws",
                side_effect=[versions, {"Content": {"CodeSha256": "wrong"}}],
            ):
                with self.assertRaises(deploy.DeploymentError):
                    deploy.publish_layers("proov-dev-api", directory, [layer.name])

    def test_whole_yaml_error_is_not_written_to_the_deployment_log(self):
        with patch.object(deploy, "deployment_target", return_value=TARGET), patch.dict(
            deploy.os.environ, {"APPLICATION_LAMBDA_YML": "password: [private-secret"}
        ), patch.object(
            deploy.sys,
            "argv",
            [
                "deploy.py",
                "--function-name",
                "proov-dev-api",
                "--api-url",
                TARGET["ApiEndpoint"],
                "--revision",
                "a" * 40,
            ],
        ), contextlib.redirect_stderr(
            io.StringIO()
        ) as output:
            self.assertEqual(1, deploy.main())
            self.assertNotIn("private-secret", output.getvalue())

    def test_target_rejects_prod_function_and_foreign_endpoints(self):
        with patch.dict(deploy.os.environ, {"AWS_REGION": "ap-northeast-2"}):
            self.assertEqual(
                TARGET, deploy.deployment_target("proov-dev-api", TARGET["ApiEndpoint"])
            )
            for name, endpoint in (
                ("proov-prod-api", TARGET["ApiEndpoint"]),
                ("proov-dev-api", "http://localhost"),
                ("proov-dev-api", TARGET["ApiEndpoint"] + "?secret=value"),
                (
                    "proov-dev-api",
                    TARGET["ApiEndpoint"].replace("ap-northeast-2", "us-east-1"),
                ),
            ):
                with self.assertRaises(deploy.DeploymentError):
                    deploy.deployment_target(name, endpoint)

    def test_existing_function_uses_direct_upload_and_preserves_infrastructure(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            function = root / "function.zip"
            function.write_bytes(b"code")
            (root / "manifest.json").write_text(
                json.dumps(
                    {"function": function.name, "layers": ["dependencies-1.zip"]}
                )
            )
            requests = []
            # 갱신이 끝난 뒤 다시 읽을 때 Lambda가 돌려주는 값이다. 갱신 요청의 응답과 RevisionId가 다르다.
            settled = {}
            read_count = 0
            interfere_on_read = 0

            def fake_aws(*arguments):
                nonlocal read_count
                requests.append(arguments)
                if arguments[:2] == ("lambda", "list-tags"):
                    return {"Tags": {"Environment": "dev"}}
                if arguments[:2] == ("lambda", "get-function-configuration"):
                    read_count += 1
                    if read_count == interfere_on_read:
                        return {**current, **settled, "Timeout": 29}
                    return {**current, **settled}
                if arguments[:2] == ("lambda", "update-function-configuration"):
                    request = json.loads((root / "function.json").read_text())
                    self.assertEqual("java21", request["Runtime"])
                    self.assertEqual("None", request["SnapStart"]["ApplyOn"])
                    self.assertEqual(
                        "lambda",
                        request["Environment"]["Variables"]["SPRING_PROFILES_ACTIVE"],
                    )
                    self.assertEqual(
                        "file:/var/task/config/application-lambda.yml",
                        request["Environment"]["Variables"][
                            "SPRING_CONFIG_ADDITIONAL_LOCATION"
                        ],
                    )
                    self.assertEqual(1024, request["MemorySize"])
                    self.assertEqual(15, request["Timeout"])
                    self.assertEqual(
                        "", request["Environment"]["Variables"]["PROOV_CONFIG_IMPORT"]
                    )
                    self.assertNotIn(
                        "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE",
                        request["Environment"]["Variables"],
                    )
                    self.assertNotIn(
                        "SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE",
                        request["Environment"]["Variables"],
                    )
                    self.assertNotIn(
                        "MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS",
                        request["Environment"]["Variables"],
                    )
                    self.assertEqual(
                        "-Xmx512m",
                        request["Environment"]["Variables"]["JAVA_TOOL_OPTIONS"],
                    )
                    self.assertNotIn(
                        "APPLICATION_LAMBDA_YML", request["Environment"]["Variables"]
                    )
                    self.assertNotIn("Role", request)
                    self.assertNotIn("VpcConfig", request)
                    self.assertEqual(
                        "keep", request["Environment"]["Variables"]["MANUAL_SETTING"]
                    )
                    self.assertEqual(
                        ["arn:external-extension:1", "layer:1"], request["Layers"]
                    )
                    self.assertEqual("fresh-revision", request["RevisionId"])
                    settled.update(
                        {
                            **request,
                            "RevisionId": "configuration-settled",
                            "Layers": [{"Arn": arn} for arn in request["Layers"]],
                        }
                    )
                    return {"RevisionId": "configuration-pending"}
                if arguments[:2] == ("lambda", "update-function-code"):
                    self.assertIn("--zip-file", arguments)
                    self.assertEqual(
                        "configuration-settled",
                        arguments[arguments.index("--revision-id") + 1],
                    )
                    settled.update(
                        {
                            "RevisionId": "code-settled",
                            "CodeSha256": deploy.sha256(function),
                        }
                    )
                    return {
                        "RevisionId": "code-pending",
                        "CodeSha256": deploy.sha256(function),
                    }
                if arguments[:2] == ("lambda", "publish-version"):
                    self.assertEqual(
                        "code-settled",
                        arguments[arguments.index("--revision-id") + 1],
                    )
                    return {"Version": "7"}
                return {}

            current = {
                "FunctionArn": ALIAS["AliasArn"],
                "PackageType": "Zip",
                "Architectures": ["x86_64"],
                "Runtime": "java21",
                "RevisionId": "fresh-revision",
                "Environment": {
                    "Variables": {
                        "MANUAL_SETTING": "keep",
                        "SPRING_PROFILES_ACTIVE": "old",
                        "JAVA_TOOL_OPTIONS": "-Xmx512m",
                        "SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE": "2",
                        "SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE": "0",
                        "MANAGEMENT_ENDPOINT_HEALTH_SHOW_DETAILS": "never",
                    }
                },
                "Layers": [
                    {"Arn": "arn:external-extension:1"},
                    {
                        "Arn": "arn:aws:lambda:ap-northeast-2:123456789012:layer:proov-dev-api-dependencies-1:1"
                    },
                ],
            }
            with patch.object(deploy, "aws", side_effect=fake_aws), patch.object(
                deploy,
                "optional_aws",
                return_value={**current, "RevisionId": "old-revision"},
            ), patch.object(deploy, "publish_layers", return_value=["layer:1"]):
                self.assertEqual(
                    "7",
                    deploy.publish_function(
                        TARGET, root, "a" * 40, root, memory_mb=1024, timeout_seconds=15
                    ),
                )
            self.assertTrue(all(arguments[0] == "lambda" for arguments in requests))
            self.assertTrue(
                all(
                    "create-function" not in arguments
                    and "put-function-concurrency" not in arguments
                    for arguments in requests
                )
            )

            # 설정 반영 직후와 코드 반영 직후 모두, 외부에서 바뀐 설정으로 버전을 게시하지 않는다.
            for interfere_on_read in (2, 3):
                with self.subTest(interfere_on_read=interfere_on_read):
                    requests.clear()
                    settled.clear()
                    read_count = 0
                    with patch.object(
                        deploy, "aws", side_effect=fake_aws
                    ), patch.object(
                        deploy, "optional_aws", return_value=current
                    ), patch.object(
                        deploy, "publish_layers", return_value=["layer:1"]
                    ):
                        with self.assertRaises(deploy.DeploymentError):
                            deploy.publish_function(
                                TARGET,
                                root,
                                "a" * 40,
                                root,
                                memory_mb=1024,
                                timeout_seconds=15,
                            )
                    self.assertFalse(
                        any(
                            arguments[:2] == ("lambda", "publish-version")
                            for arguments in requests
                        )
                    )
                    if interfere_on_read == 2:
                        self.assertFalse(
                            any(
                                arguments[:2] == ("lambda", "update-function-code")
                                for arguments in requests
                            )
                        )

    def test_configuration_guard_checks_settings_without_exposing_values(self):
        expected = {
            "Runtime": "java21",
            "Handler": "proov.lambda.LambdaHandler::handleRequest",
            "MemorySize": 3008,
            "Timeout": 28,
            "Description": "Git commit " + "a" * 40,
            "Environment": {"Variables": {"MANUAL_SETTING": "private-setting"}},
            "Layers": ["layer:1"],
            "SnapStart": {"ApplyOn": "None"},
        }
        actual = {**expected, "Layers": [{"Arn": "layer:1"}]}
        deploy.assert_deployment_configuration(actual, expected)

        for change in (
            {"Runtime": "java25"},
            {"Handler": "another.Handler::handleRequest"},
            {"MemorySize": 1024},
            {"Timeout": 15},
            {"Description": "another update"},
            {
                "Environment": {
                    "Variables": {"MANUAL_SETTING": "changed-private-setting"}
                }
            },
            {"Layers": [{"Arn": "layer:2"}]},
            {"SnapStart": {"ApplyOn": "PublishedVersions"}},
        ):
            with self.subTest(setting=next(iter(change))), self.assertRaises(
                deploy.DeploymentError
            ) as failure:
                deploy.assert_deployment_configuration({**actual, **change}, expected)
            self.assertNotIn("private-setting", str(failure.exception))

    def test_invalid_runtime_settings_are_rejected_before_any_aws_request(self):
        for memory_mb, timeout_seconds in (
            (127, 28),
            (10241, 28),
            (3072, 0),
            (3072, 30),
        ):
            with self.subTest(
                memory_mb=memory_mb, timeout_seconds=timeout_seconds
            ), patch.object(deploy, "optional_aws") as aws:
                with self.assertRaises(deploy.DeploymentError):
                    deploy.publish_function(
                        TARGET,
                        Path("/unused"),
                        "a" * 40,
                        Path("/unused"),
                        memory_mb,
                        timeout_seconds,
                    )
                aws.assert_not_called()

    def test_missing_lambda_is_not_created_by_the_pipeline(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "manifest.json").write_text(
                json.dumps({"function": "function.zip", "layers": []})
            )
            with patch.object(deploy, "optional_aws", return_value=None), patch.object(
                deploy, "aws"
            ) as aws:
                with self.assertRaises(deploy.DeploymentError):
                    deploy.publish_function(TARGET, root, "a" * 40, root)
                aws.assert_not_called()

    def test_gateway_health_must_come_from_the_new_lambda_version(self):
        def response(version, function_name="proov-dev-api"):
            payload = io.BytesIO(b'{"status":"UP"}')
            payload.status = 200
            payload.headers = {
                "X-Proov-Lambda-Version": version,
                "X-Proov-Lambda-Function": function_name,
            }
            return payload

        with patch.object(
            deploy, "urlopen", side_effect=lambda *args, **kwargs: response("7")
        ):
            deploy.smoke_api(TARGET["ApiEndpoint"], "proov-dev-api", "7")
        for wrong_version in ("6", "$LATEST", None):
            with patch.object(
                deploy,
                "urlopen",
                side_effect=lambda *args, **kwargs: response(wrong_version),
            ), patch.object(deploy.time, "sleep"):
                with self.assertRaises(deploy.DeploymentError):
                    deploy.smoke_api(TARGET["ApiEndpoint"], "proov-dev-api", "7")
        with patch.object(
            deploy,
            "urlopen",
            side_effect=lambda *args, **kwargs: response("7", "another-function"),
        ), patch.object(deploy.time, "sleep"):
            with self.assertRaises(deploy.DeploymentError):
                deploy.smoke_api(TARGET["ApiEndpoint"], "proov-dev-api", "7")

    def test_extension_layer_limit_is_checked_before_publishing(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "manifest.json").write_text(
                json.dumps(
                    {"function": "function.zip", "layers": ["one.zip", "two.zip"]}
                )
            )
            current = {
                "FunctionArn": ALIAS["AliasArn"],
                "PackageType": "Zip",
                "Architectures": ["x86_64"],
                "Runtime": "java21",
                "Layers": [{"Arn": f"arn:extension:{index}"} for index in range(4)],
            }

            def fake_aws(*arguments):
                if arguments[:2] == ("lambda", "get-function-configuration"):
                    return current
                return {"Tags": {"Environment": "dev"}}

            with patch.object(deploy, "aws", side_effect=fake_aws), patch.object(
                deploy, "optional_aws", return_value=current
            ), patch.object(deploy, "publish_layers") as layers:
                with self.assertRaises(deploy.DeploymentError):
                    deploy.publish_function(TARGET, root, "a" * 40, root)
                layers.assert_not_called()

    def test_unreadable_or_conflicting_existing_variables_are_not_overwritten(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "manifest.json").write_text(
                json.dumps({"function": "function.zip", "layers": []})
            )
            base = {
                "FunctionArn": ALIAS["AliasArn"],
                "PackageType": "Zip",
                "Architectures": ["x86_64"],
                "Runtime": "java21",
            }
            for environment in (
                {"Error": {"ErrorCode": "KMSAccessDenied"}},
                {"Variables": {"SPRING_DATASOURCE_URL": "private-url"}},
                {"Variables": {"SPRING_DATASOURCE_HIKARI_IDLE_TIMEOUT": "10000"}},
                {"Variables": {"SPRING_JPA_HIBERNATE_DDL_AUTO": "create"}},
            ):
                current = {**base, "Environment": environment}

                def fake_aws(*arguments):
                    if arguments[:2] == ("lambda", "get-function-configuration"):
                        return current
                    if arguments[:2] == ("lambda", "list-tags"):
                        return {"Tags": {"Environment": "dev"}}
                    return {}

                with patch.object(deploy, "aws", side_effect=fake_aws), patch.object(
                    deploy, "optional_aws", return_value=current
                ), patch.object(deploy, "publish_layers") as layers:
                    with self.assertRaises(deploy.DeploymentError):
                        deploy.publish_function(TARGET, root, "a" * 40, root)
                    layers.assert_not_called()


class WorkflowTest(unittest.TestCase):
    def setUp(self):
        directory = Path(__file__).resolve().parents[1] / ".github/workflows"
        self.ci = yaml.load((directory / "ci.yml").read_text(), Loader=yaml.BaseLoader)
        self.dev = yaml.load(
            (directory / "deploy-dev.yml").read_text(), Loader=yaml.BaseLoader
        )

    def test_only_successful_develop_pushes_call_auto_deployment(self):
        job = self.ci["jobs"]["deploy-dev"]
        self.assertEqual("check", job["needs"])
        self.assertIn("github.event_name == 'push'", job["if"])
        self.assertIn("github.ref == 'refs/heads/develop'", job["if"])
        self.assertEqual("./.github/workflows/deploy-dev.yml", job["uses"])
        self.assertEqual("deploy", job["with"]["mode"])
        self.assertEqual(
            {"APPLICATION_LAMBDA_YML": "${{ secrets.APPLICATION_LAMBDA_YML }}"},
            job["secrets"],
        )
        self.assertNotIn("publish", self.ci["jobs"])
        self.assertIn("workflow_call", self.dev["on"])
        self.assertNotIn("push", self.dev["on"])
        self.assertEqual("dev", self.dev["jobs"]["dev"]["environment"])
        self.assertEqual(
            "false", self.dev["jobs"]["dev"]["concurrency"]["cancel-in-progress"]
        )

    def test_application_yaml_is_loaded_from_the_dev_environment_only(self):
        job = self.dev["jobs"]["dev"]
        step = next(
            step
            for step in job["steps"]
            if step.get("name") == "Package private dev configuration"
        )
        self.assertEqual(
            "${{ secrets.APPLICATION_LAMBDA_YML }}",
            step["env"]["APPLICATION_LAMBDA_YML"],
        )
        self.assertIn("LAMBDA_MEMORY_MB", job["env"])
        self.assertIn("LAMBDA_TIMEOUT_SECONDS", job["env"])
        self.assertEqual(
            "true",
            self.dev["on"]["workflow_call"]["secrets"]["APPLICATION_LAMBDA_YML"][
                "required"
            ],
        )
        self.assertEqual(
            "${{ vars.LAMBDA_MEMORY_MB || '3008' }}", job["env"]["LAMBDA_MEMORY_MB"]
        )

    def test_manual_validation_and_rollback_remain_available(self):
        inputs = self.dev["on"]["workflow_dispatch"]["inputs"]
        self.assertEqual("validate", inputs["mode"]["default"])
        self.assertEqual(["validate", "deploy", "rollback"], inputs["mode"]["options"])
        self.assertEqual(
            "${{ github.sha }}", self.dev["jobs"]["dev"]["steps"][0]["with"]["ref"]
        )

    def test_superseded_commit_is_skipped_before_aws_authentication(self):
        steps = self.dev["jobs"]["dev"]["steps"]
        freshness = next(step for step in steps if step.get("id") == "revision")
        credentials = next(
            step
            for step in steps
            if step.get("uses", "").startswith("aws-actions/configure-aws-credentials@")
        )
        self.assertLess(steps.index(freshness), steps.index(credentials))
        self.assertIn("steps.revision.outputs.current == 'true'", credentials["if"])
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for current, expected_output in (
                ("a" * 40, "current=true"),
                ("b" * 40, "current=false"),
            ):
                environment = {
                    **deploy.os.environ,
                    "EXPECTED_REVISION": "a" * 40,
                    "GITHUB_REPOSITORY": "test/repo",
                    "GITHUB_OUTPUT": str(root / "output"),
                    "GITHUB_STEP_SUMMARY": str(root / "summary"),
                }
                script = f"gh() {{ printf '%s\\n' '{current}'; }}\n" + freshness["run"]
                result = subprocess.run(
                    ["bash", "-euo", "pipefail", "-c", script],
                    capture_output=True,
                    text=True,
                    env=environment,
                )
                self.assertEqual(0, result.returncode)
                self.assertEqual(
                    expected_output,
                    (root / "output").read_text().strip().splitlines()[-1],
                )


if __name__ == "__main__":
    unittest.main()
