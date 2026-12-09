#!/usr/bin/env bash
set -euo pipefail

target=${1:?expected environment}
export PROOV_SERVER_IMAGE=${2:?expected image digest}
cd -- "${3:?expected deployment directory}"
case "$target" in
  dev|prod) ;;
  *) exit 2 ;;
esac
[[ "$PROOV_SERVER_IMAGE" =~ ^ghcr\.io/[a-z0-9._/-]+@sha256:[a-f0-9]{64}$ ]]
compose=(docker compose -f docker/compose.base.yaml -f "docker/compose.$target.yaml")
configured_image=$("${compose[@]}" config --images)
[[ "$configured_image" == "$PROOV_SERVER_IMAGE" ]]
"${compose[@]}" pull app
"${compose[@]}" up --detach --no-build --no-deps app

container=$("${compose[@]}" ps --quiet app)
running_image=$(docker inspect --format '{{.Image}}' "$container")
expected_image=$(docker image inspect --format '{{.Id}}' "$PROOV_SERVER_IMAGE")
[[ "$running_image" == "$expected_image" ]]
# A redirect or an empty 204 response does not confirm the Spring Boot health endpoint.
health_status=$(curl --fail --silent --show-error --retry 20 --retry-delay 3 --retry-all-errors \
  --max-time 5 --retry-max-time 90 --output /dev/null --write-out '%{http_code}' \
  http://127.0.0.1:8080/actuator/health)
[[ "$health_status" == 200 ]]
