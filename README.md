# Proov Server

## 로컬 실행

1. .env.sample을 .env로 복사하고 DB 설정과 JWT_SECRET을 채웁니다.
2. 사용할 제공자의 Client ID와 아래 서버 키를 설정합니다. Client ID 여러 개는 쉼표로 구분합니다.
3. Docker를 실행한 뒤 서버를 시작합니다.

   ```bash
   docker compose --env-file .env -f docker/compose.local.yaml up -d
   ./gradlew bootRun
   ```

DB는 PostgreSQL을 사용합니다. 로컬은 DDL_AUTO=update, dev/prod는 변경 SQL 적용 후 validate를 사용합니다.

## 소셜 로그인

1. 앱의 소셜 로그인 SDK에서 ID 토큰을 받습니다.
2. POST /api/v1/auth/login에 provider와 idToken을 보냅니다. Apple은 authorizationCode도 필수입니다.
3. SIGNED_IN이면 우리 토큰으로 API를 호출합니다. SIGNUP_REQUIRED이면 signupToken과 nickname으로 POST /api/v1/users를 호출합니다.

기존 회원 로그인은 Redis를 호출하지 않습니다. 신규 가입 대기는 Redis에 10분 보관하므로 Redis 장애 중에는 신규 가입을 진행할 수 없습니다. 카카오는 개발자 콘솔에서 OpenID Connect를 켜야 합니다. Google의 serverClientId를 사용한다면 Web Client ID를, Kakao SDK라면 초기화에 사용한 앱 키를 서버 audience 목록에 넣습니다.

## 환경변수와 키

실제 비밀값은 .env 또는 배포 환경의 비밀 저장소에만 넣습니다. application.yml에는 환경변수 참조만 둡니다.

| 항목 | 용도 |
| --- | --- |
| JWT_SECRET | 우리 Access JWT 서명키. openssl rand -base64 48 등으로 생성 |
| *_CLIENT_IDS | 제공자 ID 토큰의 audience 검증. Client ID는 비밀키가 아님 |
| APPLE_TEAM_ID / APPLE_KEY_ID / APPLE_PRIVATE_KEY_PATH | Apple 코드 교환과 토큰 폐기에 사용하는 ES256 client_secret 서명 |
| APPLE_REDIRECT_URI | 웹 코드 교환 시 등록한 반환 주소. 네이티브 로그인은 비워 둠 |
| OAUTH_TOKEN_ENCRYPTION_KEY | Apple Refresh Token 저장용 AES-256 키. openssl rand -base64 32 등으로 생성 |
| KAKAO_ADMIN_KEY | 서버의 Kakao 사용자 연결 해제 |
| GOOGLE_CLIENT_SECRET / KAKAO_CLIENT_SECRET | 현재 미사용. Google/Kakao 인가 코드를 서버에서 교환할 때 필요한 보관 항목 |

Apple을 활성화하면 서명키와 암호화 키가, Kakao를 활성화하면 Admin Key가 필요합니다. 누락된 채 시작되지 않도록 설정을 검증합니다. Apple .p8은 저장소 밖의 서버 전용 파일이나 비밀 저장소로 관리하며 Git과 Docker 이미지에 넣지 않습니다.

KAKAO_CLIENT_IDS에는 같은 Kakao 앱의 키만 넣고 그 앱의 Admin Key를 사용합니다. Apple은 iOS App ID와 웹 Services ID별 토큰을 따로 보관해 한쪽 로그인이 다른 쪽 자격증명을 덮어쓰지 않게 합니다.

암호화 키는 JWT_SECRET과 분리합니다. 키만 바꾸면 이전 Apple 토큰을 복호화할 수 없으므로, 교체할 때는 기존 암호문을 새 키로 전환하는 절차가 필요합니다. 키와 원문 토큰은 노션이나 PR에 쓰지 않습니다.

기본 프로필은 local이며 Spring은 저장소 루트의 .env를 읽습니다. dev/prod Compose는 .env.dev와 .env.prod를 env_file로 주입합니다. Compose 없이 실행하면 SPRING_PROFILES_ACTIVE와 환경변수를 직접 전달합니다.

## 토큰 갱신과 탈퇴

Refresh Token은 사용할 때마다 교체합니다. 동시 요청은 앱에서 하나로 합쳐야 하며, 회전 직후 10초 안의 중복은 409 REFRESH_TOKEN_RACE입니다. 이후 이전 토큰 재사용은 해당 로그인 세션을 폐기합니다.

로그아웃은 현재 세션만, 탈퇴는 모든 세션을 차단합니다. 탈퇴 시 우리 DB의 회원을 soft delete하고 소셜 ID와 닉네임을 해제합니다.

Apple과 Kakao 연결 해제는 DB 트랜잭션 밖에서 호출합니다. 삭제와 재시도 작업을 같은 트랜잭션으로 저장하므로 외부 장애가 계정 삭제를 되돌리지는 않습니다.

탈퇴 응답을 오래 지연시키지 않도록 한 건만 즉시 호출합니다. 남은 Apple Client ID의 작업은 스케줄러가 이어서 처리합니다.

| revocationStatus | 의미 |
| --- | --- |
| COMPLETED | 외부 연결 해제 완료 |
| PENDING | 계정 삭제 완료. 외부 연결 해제는 재시도 중 |
| MANUAL_REQUIRED | 계정 삭제 완료. 이전 Apple 토큰이 없어 응답 URL로 수동 해제 안내 필요 |
| NOT_REQUIRED | 현재 Google ID 토큰 전용 흐름으로 별도 연결 해제 작업 없음 |

PENDING 동안 같은 소셜 계정의 로그인과 가입은 409 WITHDRAWAL_PENDING입니다. 완료 전 재가입을 허용하면 재시도 작업이 새 계정의 연결까지 끊을 수 있기 때문입니다. 작업이 끝나면 외부 자격증명과 작업 행을 지웁니다.

## 테스트

```bash
./gradlew build
```

Docker가 필요합니다. PostgreSQL 17과 Redis 7.4는 실제 컨테이너로, 제공자 응답은 목업으로 검증합니다. 로컬 HTTP 테스트는 실제 Tomcat과 ID 토큰 서명 검증을 거칩니다. 제공자 실계정 로그인과 모바일 SDK 연동 검증은 별도입니다.

## 기존 DB 전환

배포 전 백업 후 아래 SQL을 순서대로 적용합니다. 자동 실행되지 않습니다.

1. src/main/resources/db/manual/20261129_account_lifecycle.sql
2. src/main/resources/db/manual/20261130_social_auth_hardening.sql
3. src/main/resources/db/manual/20261201_domain_entities.sql

새 엔티티의 컬럼과 인덱스는 Hibernate 매핑에서 생성했습니다. 테스트에서 SQL 적용 결과와 ORM 생성 스키마를 비교해 별도 정의가 어긋나지 않는지 확인합니다. 기존 Refresh Token 테이블이 있는 환경도 세션 관리 컬럼을 보완하며 행은 보존합니다.

시각은 Instant와 PostgreSQL timestamptz를 사용합니다. 애플리케이션 DB 연결도 UTC로 고정하며, 클라이언트는 변환한 UTC 값을 전달합니다.

기존 회원은 보존하며 ID는 TSID varchar(13)입니다. Apple 로그인은 authorizationCode가 필수인 계약에 맞춰야 합니다. 사진 업로드와 아직 없는 모임 데이터 정리는 이 PR 범위가 아닙니다.

## 후속 보안 작업

- [ ] `auth-nonce`: 로그인 요청과 ID 토큰을 묶는 nonce 검증과 재전송 방어를 추가합니다. 기존 회원 로그인이 Redis 장애에 의존하지 않는 저장 방식, Android와 iOS SDK의 전달 방식, 동시 제출과 장애 시 동작을 함께 검증합니다.

현재는 ID 토큰의 서명, 발급자, audience, 만료와 필수 클레임을 검증하지만 로그인 시도별 nonce는 검증하지 않습니다. 특히 Google과 Kakao의 유효한 ID 토큰은 만료 전 재제출될 수 있으므로 토큰을 로그나 URL에 남기지 않아야 합니다. Apple의 일회용 인가 코드 교환과 계정 대조는 유지합니다.
