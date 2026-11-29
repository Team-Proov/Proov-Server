# Proov Server

## 로컬 실행

1. `.env.sample`을 `.env`로 복사하고 DB 설정, `JWT_SECRET`, 제공자별 `*_CLIENT_IDS`를 채웁니다.
2. `JWT_SECRET`은 `openssl rand -base64 48`처럼 난수 생성기로 만듭니다. Client ID는 여러 개일 때 쉼표로 구분합니다.
3. 로컬 DB와 서버를 실행합니다.

   ```bash
   docker compose --env-file .env -f docker/compose.local.yaml up -d
   ./gradlew bootRun
   ```

소셜 제공자가 발급한 ID 토큰으로 `POST /api/v1/auth/login`을 호출합니다. 카카오는 개발자 콘솔에서 OpenID Connect를 활성화해야 합니다.

## 테스트

```bash
./gradlew build
```

통합 테스트는 Testcontainers PostgreSQL·Redis를 사용하므로 Docker가 실행 중이어야 합니다.

## 기존 DB 전환

PR #4의 기존 DB가 있다면 배포 전 백업 후 `src/main/resources/db/manual/20261129_account_lifecycle.sql`을 적용합니다. 이 SQL은 자동 실행되지 않습니다. 기존 회원을 삭제하지 않고 닉네임을 채우며 ID를 `varchar(13)`으로 유지합니다. 새 로컬 DB는 `DDL_AUTO=update`, 운영은 변경 SQL 적용 후 `DDL_AUTO=validate`를 사용합니다.

Redis는 가입 대기 신원만 기본 10분 동안 저장합니다. 원문 가입/Refresh Token은 저장하지 않습니다. 로컬 Redis는 외부에 노출하지 않고 영속화를 사용하지 않습니다. 개발·운영 Redis 주소와 인증은 환경변수로 별도 주입합니다.

## 인증 흐름

- 신규 소셜 로그인: `200 / SIGNUP_REQUIRED`와 가입 토큰 → `POST /api/v1/users`에 닉네임과 제출
- 기존 소셜 로그인: `200 / SIGNED_IN`과 Access·Refresh Token
- Refresh Token 회전: `POST /api/v1/auth/refresh`; 앱은 동시 요청을 하나로 합치고 새 토큰으로 함께 교체
- 중복 회전의 10초 유예는 새 토큰 재반환이 아닌 `409 REFRESH_TOKEN_RACE`; 이후 이전 토큰 재사용은 해당 세션 폐기
- 로그아웃은 현재 세션, 탈퇴는 모든 세션을 폐기하며 이미 발급된 Access Token도 차단
- 탈퇴는 soft delete하면서 소셜 식별 정보·닉네임을 해제하므로 같은 소셜 계정 재가입은 새 회원 ID를 받음

로그인 응답은 PR #4의 단일 Access Token에서 상태별 응답으로 변경됩니다. 기존 토큰에는 세션 식별자가 없어 재로그인이 필요합니다. 회원 사진 업로드, 모임·공약 정리, 제공자 자체 권한 취소 API는 별도 범위입니다.
