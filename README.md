# 수업 관리 (학생 태블릿 관리)

수업 시간에 선생님이 반 학생 태블릿을 관리하는 도구입니다.

- **학생 앱** (`TabletCheck/`): 안드로이드 앱. GitHub Actions가 빌드해서 [Releases의 `app`](https://github.com/phk6601-ship-it/table-check/releases/tag/app)에 `class-guard.apk`로 올립니다.
- **선생님 화면** (`docs/`): 웹 페이지. GitHub Pages로 `https://phk6601-ship-it.github.io/table-check/` 에서 엽니다.
- **보안 규칙** (`database.rules.json`): Firebase Realtime Database → 규칙 탭에 붙여 넣습니다.

## 기능
- 반·번호·이름 등록 (선생님이 올린 명단과 맞아야 등록)
- 수업 시작/종료 (반별, 50분 뒤 자동 종료, 여러 선생님 사용 가능)
- 전체 잠금, 유튜브 차단, AI 앱·사이트 차단 (선생님이 허용할 때만)
- 링크 보내서 바로 열기, 집중 모드
- 10초마다 작은 화면 사진, 칸을 누르면 1초마다 실시간 보기 (학생 화면에 표시됨)
- 앱 종료·삭제·VPN 끄기·와이파이 끄기 감지 → 선생님 화면 알림

## 동작 원칙
- 선생님이 「수업 시작」을 누른 시간에만 화면 사진과 사용 기록을 보냅니다. 대기 중에는 30초마다 수업 시작 여부만 확인합니다.
- 수업이 끝나면 화면 사진은 지웁니다.
- 구글 Play 프로텍트 차단 대상 권한(접근성, 알림 접근, SMS)은 쓰지 않습니다.

## Firebase 준비 (관리 선생님)
1. 새 프로젝트 → Realtime Database (싱가포르, 잠금 모드)
2. Authentication → 익명, Google 사용 설정
3. Authentication → 설정 → 승인된 도메인에 `phk6601-ship-it.github.io` 추가
4. 프로젝트 설정 → 웹 앱 추가 → `firebaseConfig` 값을 `docs/index.html`과 `TabletCheck/.../Cfg.java`에 넣기
5. `database.rules.json`의 `__ADMIN_EMAIL__`을 관리자 이메일로 바꿔 규칙 탭에 붙여 넣기
