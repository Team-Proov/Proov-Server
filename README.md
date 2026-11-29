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

통합 테스트는 Testcontainers PostgreSQL을 사용하므로 Docker가 실행 중이어야 합니다.
