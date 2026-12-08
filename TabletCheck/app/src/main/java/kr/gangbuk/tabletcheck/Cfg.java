package kr.gangbuk.tabletcheck;

/** 서버(Firebase) 설정과 동작 주기. */
final class Cfg {
    private Cfg() {}

    // ★ 선생님 Firebase 프로젝트 값 (firebaseConfig의 apiKey, databaseURL)
    static final String API_KEY = "AIzaSyB-RZp0BDcq4JwsIux2RPRHPLVYvidqGj8";
    static final String DB_URL = "https://table-guard-default-rtdb.asia-southeast1.firebasedatabase.app";

    static final int GRADE = 6;
    static final int CLASS_COUNT = 5;
    static final int MAX_NUM = 30;

    static final long IDLE_POLL_MS = 30_000;    // 수업이 없을 때: 30초마다 "수업 시작했나?" 확인
    static final long ACTIVE_POLL_MS = 2_000;   // 수업 중: 2초마다 선생님 명령 확인
    static final long STATUS_MS = 15_000;       // 수업 중 상태 보고 주기
    static final long IDLE_SEEN_MS = 5 * 60_000; // 대기 중 "켜져 있음" 보고 주기

    static final String DEFAULT_PIN = "";   // 기본 비밀번호 없음: 선생님 사이트 ⚙️ 관리에서 정한 비밀번호로만 열려요

    static boolean configured() {
        return !API_KEY.startsWith("__") && DB_URL.startsWith("https://");
    }
}
