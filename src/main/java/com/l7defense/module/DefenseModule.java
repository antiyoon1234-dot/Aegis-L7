package com.l7defense.module;

public enum DefenseModule {
    PING("ping", "Ping-before-Join 검사"),
    VPN("vpn", "GeoIP 및 VPN/데이터센터 검사"),
    ENTROPY("entropy", "무작위 및 알트 닉네임 감지"),
    GUI_CAPTCHA("gui_captcha", "인벤토리 GUI 캡챠"),
    ENTITY_CAPTCHA("entity_captcha", "3D 아머스탠드 캡챠"),
    RP_CAPTCHA("rp_captcha", "리소스팩 해시 캡챠"),
    MAP_CAPTCHA("map_captcha", "지도 OCR 캡챠"),
    PACKET_SPAM("spam", "포스트-로그인 인벤토리 패킷 스팸"),
    MOVEMENT("movement", "Baritone 등 기계적 시점 이동 감지"),
    BRAND("brand", "클라이언트 Brand 페이로드 타이밍"),
    EXPLOIT_CRASHER("exploit", "NBT 폭탄 및 Tab-Complete 크래셔 방어"),
    CHAT_AI("chat_ai", "유사도(머신러닝) 기반 챗봇 스팸 필터"),
    GEYSER_BLOCK("geyser_block", "Geyser/Floodgate(베드락) 스푸핑 차단"),
    SLP_CRASHER("slp_crasher", "핑 스크래퍼 역공격 (Scanner Crash)"),
    HONEYPOT("honeypot", "투명 NPC 허니팟 (킬아우라 감지)"),
    MACRO_CHECK("macro_check", "마우스 매크로 주파수 분석 (Auto-Clicker)"),
    MAP_STEALER("map_stealer", "월드 다운로더(WDL) 맵 유출 차단"),
    LIGHT_CRASHER("light_crasher", "조명 연산 랙(FastPlace/Nuker) 차단"),
    ANTI_XRAY("anti_xray", "통계 및 채굴 패턴 기반 엑스레이(X-Ray) 감지"),
    ANTI_FLY("anti_fly", "비행 핵(Fly/Glide) 감지 및 위치 복귀"),
    ANTI_SPEED("anti_speed", "스피드 핵(Speed/BHop) 감지 및 위치 복귀"),
    ANTI_NOFALL("anti_nofall", "낙하 데미지 무시(NoFall) 감지 및 데미지 적용"),
    ANTI_JESUS("anti_jesus", "수상 보행(Jesus/WaterWalk) 감지 및 차단"),
    ANTI_REACH("anti_reach", "공격 사거리 핵(Reach) 감지 및 타격 취소"),
    ANTI_KILLAURA("anti_killaura", "킬아우라(시야각/벽 타격/MultiAura) 감지 및 취소"),
    ANTI_FASTBREAK("anti_fastbreak", "빠른 채굴/뉴커(FastBreak/Nuker) 감지 및 취소"),
    ANTI_SCAFFOLD("anti_scaffold", "스캐폴드(Scaffold) 비정상 설치 감지 및 취소"),
    ANTI_TIMER("anti_timer", "타이머(Timer) 틱 가속 감지 및 차단"),
    ANTI_CRITICALS("anti_criticals", "크리티컬 핵(Packet Criticals) 감지 및 취소"),
    ANTI_VELOCITY("anti_velocity", "안티 넉백(Anti-KB/Velocity) 감지"),
    ANTI_FASTUSE("anti_fastuse", "빠른 음식 섭취/활 차징(FastEat/FastBow) 감지 및 취소"),
    ANTI_PHASE("anti_phase", "벽 뚫기(Phase/NoClip) 감지 및 위치 복귀"),
    ANTI_STEP("anti_step", "스텝/하이점프(Step/HighJump) 감지 및 위치 복귀"),
    ANTI_INVMOVE("anti_invmove", "인벤토리 이동/클릭(InvMove) 감지 및 차단"),
    ANTI_ELYTRA("anti_elytra", "겉날개 비행 핵(ElytraFly) 감지 및 차단");

    private final String id;
    private final String description;

    DefenseModule(String id, String description) {
        this.id = id;
        this.description = description;
    }

    public String getId() { return id; }
    public String getDescription() { return description; }

    public static DefenseModule fromId(String id) {
        for (DefenseModule module : values()) {
            if (module.id.equalsIgnoreCase(id)) return module;
        }
        return null;
    }
}
