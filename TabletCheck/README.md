# 태블릿 점검 (시험용)

교육청 관리 태블릿에서 수업 관리 앱에 필요한 기능이 되는지 확인하는 시험용 앱입니다.
기록은 태블릿 안에만 남고 밖으로 보내지 않습니다.

## 확인하는 것
1. 앱 설치가 되는지 (출처를 알 수 없는 앱 설치)
2. 접근성 서비스 → 유튜브 감지·차단, 브라우저 주소, 잠금 화면
3. 알림 접근 → 지금 재생 중인 영상 제목·채널
4. 다른 앱 위에 표시 → 잠금 화면 (보조)
5. 배터리 최적화 제외
6. Firebase 서버 연결 (학교 와이파이)

## APK 만들기 (GitHub Actions)
1. GitHub에서 새 저장소 만들기 (Public)
2. 이 폴더의 파일 전부(.github 폴더 포함)를 업로드 → main 브랜치에 커밋
3. Actions 탭에서 "APK 만들기"가 끝날 때까지 3~5분 대기
4. Releases → "태블릿 점검 (시험용)" → tablet-check-test.apk

태블릿 다운로드 주소:
https://github.com/<계정>/<저장소>/releases/download/test/tablet-check-test.apk
