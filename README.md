<div align="center">
  <img src="https://via.placeholder.com/150x150/20232a/61dafb?text=Aegis+L7" width="120" height="120" alt="Logo">
  <h1>🛡️ Aegis-L7 Defense & Anti-Cheat Plugin</h1>
  <p><strong>완벽한 메모리 관리와 Thread-Safe 설계를 갖춘 마인크래프트 올인원 L7 DDoS 방어 · 패킷 Anti-Xray · 종합 안티치트 플러그인</strong></p>

[![Platform](https://img.shields.io/badge/Platform-Paper%201.20.4+-333333.svg?style=flat-square)](#)
[![Java](https://img.shields.io/badge/Java-17+-orange.svg?style=flat-square)](#)
[![Modules](https://img.shields.io/badge/Defense%20Modules-35-2ea44f.svg?style=flat-square)](#)
[![Redis](https://img.shields.io/badge/Sync-Redis-dc382d.svg?style=flat-square)](#)
[![Discord](https://img.shields.io/badge/Alerts-Discord%20Webhook-5865F2.svg?style=flat-square)](#)
[![License](https://img.shields.io/badge/License-MIT-blue.svg?style=flat-square)](#)

Aegis-L7은 Paper 서버를 겨냥한 **지능형 L7 DDoS 공격, 대규모 봇넷(Botnet), 익스플로잇 크래셔(NBT 폭탄/패킷 스팸), 엑스레이(X-Ray/ESP), 그리고 16종의 이동·전투·블록·행동 핵(Cheat)**을 단일 플러그인에서 통합 차단합니다.

`WeakReference`/`UUID` 기반 GC 안전 구조와 `BlockPosKey`/`SafePosition` 설계로 `CraftPlayer`·`CraftWorld` 메모리 누수를 원천 차단하며, 총 **35개 방어 모듈**을 인게임 페이지네이션 GUI와 명령어로 실시간 제어할 수 있습니다.

</div>


---

## 📑 목차 (Table of Contents)
1. [설치 및 요구사항](#-설치-및-요구사항-installation)
2. [프록시 서버 주의사항 (필독)](#-필독-프록시bungeecord--velocity-서버-사용-시-주의사항)
3. [핵심 기능 및 전체 35개 모듈](#-핵심-기능-및-전체-35개-모듈)
4. [종합 안티치트 & VL 처벌 시스템](#-종합-안티치트-16종--vl-처벌-시스템)
5. [Discord Webhook & 위반 로그](#-discord-webhook-알림--위반-로그-기록)
6. [명령어 및 권한](#-명령어-및-권한-commands--permissions)
7. [자주 묻는 질문 / 트러블슈팅](#-자주-묻는-질문-faq--트러블슈팅)

---

## 📦 설치 및 요구사항 (Installation)

1. **Java 17 이상**, **Paper 1.20.4 이상** 서버가 필요합니다.
2. `build/libs/L7DefensePlugin-1.0.0.jar` (또는 GitHub Releases 최신 빌드)를 서버의 `plugins/` 폴더에 넣고 서버를 구동합니다.
3. `plugins/L7DefensePlugin/config.yml`이 자동 생성되면 서버 환경에 맞게 설정을 조정합니다.
4. (선택) **Discord 실시간 알림**: `config.yml`의 `discord-webhook` 섹션에 웹후크 URL을 입력하고 `/l7def reload` 후 `/l7def discord test`로 확인하세요.
5. (선택) **Redis 멀티서버 동기화**: `config.yml`의 `endgame-features.redis-sync`에 Redis 접속 정보를 입력하고 `/l7def reload`를 실행하세요.

> **소스 빌드 및 테스트**
> ```bash
> ./gradlew test jar
> ```

---

## ⚠️ [필독] 프록시(BungeeCord / Velocity) 서버 사용 시 주의사항

**프록시 서버나 TCPShield 같은 DDoS 방어망 뒤의 백엔드 서버**에서는 플레이어의 서버 목록 핑(SLP)이 백엔드 서버로 전달되지 않습니다. 따라서 아래 모듈이 활성화되어 있으면 정상 유저가 오탐될 수 있습니다.

```yaml
# 프록시 백엔드 환경 권장 설정 (기본값 false 적용)
dynamic-modules:
  ping:
    enabled: false
  vpn:
    enabled: false

advanced-heuristics:
  hostname-validation:
    block-numeric-ip: false
```

---

## 🚀 핵심 기능 및 전체 35개 모듈

Aegis-L7은 총 **6개의 방어 계층(Layer)**으로 구성되어 있습니다.

### 🌐 1. 네트워크 및 접속 전 방어 (Pre-Login & Network)
* **접속률 제한 (Rate Limit) & 공격 모드 자동 감지**: 단시간 내 과도한 접속 IP를 자동 차단하고, 임계치 초과 시 공격 방어 모드를 활성화합니다. (리로드 시에도 활성 IP 차단 목록 보존)
* **Ping Flood 역공격 (`slp_crasher`)**: 핑 플러드 봇을 네트워크 단에서 차단합니다.
* **Ping-Before-Join (`ping`) & 재접속 검증**: 핑 기록이 없는 봇 접속을 검증하며, 재접속 지연 검증(Soft Captcha)을 지원합니다.
* **봇 닉네임 엔트로피 (`entropy`) & 베드락 스푸핑 (`geyser_block`)**: 무작위 생성 닉네임과 비인가 Geyser/Floodgate 우회 접속을 식별합니다.
* **GeoIP & Anti-VPN (`vpn`)**: VPN/프록시/데이터센터 IP를 차단하고, 공격 상황에서만 허용 국가 외 해외 IP를 독립적으로 락다운할 수 있습니다.
* **OS 방화벽 연동 (`FirewallManager`) & Redis 동기화 (`RedisManager`)**: Linux `iptables`/`ufw` 커널 드롭 및 Redis Pub/Sub 클러스터 실시간 밴 동기화를 지원합니다.

### 🖼️ 2. 차세대 스마트 캡챠 (Smart Captchas)
* **GUI 인벤토리 캡챠 (`gui_captcha`)**: 인벤토리 클릭 검증 (Ghost Item 방지).
* **3D 엔티티 타격 캡챠 (`entity_captcha`)**: `setVisibleByDefault(false)`로 본인에게만 보이는 아머스탠드 타격 검증 (O(1) UUID 보호, 타인 노출 차단).
* **지도 OCR 캡챠 (`map_captcha`)**: MapView 풀 재사용 및 메인 스레드 `saveConfig()` 랙 제거, 사망 시 아이템 복사(Dupe) 방지.
* **리소스팩 해시 캡챠 (`rp_captcha`)**: 경량 검증 팩 적용 여부 확인 (네트워크 다운로드 실패/타임아웃 시 영구 IP 차단 없이 재시도 유도).

### 🧠 3. AI · 휴리스틱 · 익스플로잇 방어 (Post-Login & Exploit)
* **AI 채팅 필터 (`chat_ai`)**: Levenshtein 편집 거리 유사도 기반 개인/글로벌 봇넷 도배 차단 및 RTL/Bidi 특수문자 클라이언트 크래시 방어.
* **NBT 폭탄 & Tab-Complete 방어 (`exploit`)**: 책/표지판 대용량 NBT, 탭 자동완성 플러드, 초대용량 커스텀 페이로드 차단.
* **조명 연산 크래셔 (`light_crasher`) & 패킷 스팸 (`spam`)**: 고속 광원 블록 조작 및 인벤토리/상호작용 패킷 폭주 차단.
* **클라이언트 모드/브랜드 검증 (`map_stealer`, `brand`)**: WorldDownloader(WDL) 맵 유출 채널 및 비정상 Client Brand 페이로드 차단.
* **투명 허니팟 (`honeypot`) & 매크로 주파수 분석 (`macro_check`) & 시점 휴리스틱 (`movement`)**: 대상 전용 숨김 킬아우라 허니팟, 오토클리커 표준편차/CPS 분석, Baritone 스냅 에임 감지.

### 💎 4. 패킷 난수화 & 허니팟 Anti-Xray (`anti_xray`)
* **Paper Engine-Mode 2 자동 설정**: `/l7def xray engine2`로 `config/paper-world-defaults.yml` 패킷 난수화를 자동 적용합니다.
* **실시간 패킷 마스킹 & 가짜 광석 허니팟**: 벽 속에 밀폐된 희귀 광석을 암석으로 위장하고, 가짜 다이아몬드/고대 잔해 허니팟 패킷을 자동/수동(`/l7def xray decoy`) 주입하여 ESP/텍스처팩 유저를 즉시 적발합니다.
* **런타임 원상복구 & 월드 누수 방지**: `anti_xray`를 OFF로 전환하면 마스킹된 모든 블록과 허니팟을 즉시 복원하며, `BlockPosKey` 기반으로 월드 언로드 시 메모리 누수를 방지합니다.

---

## 🛡️ 종합 안티치트 (16종) & VL 처벌 시스템

핵 감지 시 **즉시 행동 차단(위치 복귀 / 타격 취소 / 채굴·설치 취소 / 낙하 데미지 강제 적용)**과 동시에 모듈별 **위반 점수(VL)**를 독립 감쇠(기본 60초) 방식으로 누적합니다. VL이 임계치에 도달하면 각 모듈에 설정된 처벌 수위(`NOTIFY` / `KICK` / `BAN`)가 발동합니다.

> **오탐 안전 기본값**: 모든 안티치트 모듈의 기본 처벌은 `NOTIFY`(행동만 즉시 차단하고 관리자 경고 및 로그 기록)로 설정되어 있습니다. 실서버 확인 후 `/l7def gui` 또는 `/l7def penalty`로 원하는 모듈만 `KICK`/`BAN`으로 상향하세요.

| 분류 | 모듈 ID | 차단 대상 및 동작 |
|---|---|---|
| **이동 (Movement)** | `anti_fly` | 공중 상승(Fly/AirJump) · 중력 무시 체공(Hover/Glide) 감지 → 안전 지면 복귀 (겉날개·점프강화·부유·넉백 유예 반영, 독/기아 우회 차단) |
| **이동 (Movement)** | `anti_speed` | 수평 이동 속도 초과(Speed/BHop) 감지 → 위치 복귀 (신속·얼음·영혼가속·물갈퀴·돌고래·천장·지연 자동 보정) |
| **이동 (Movement)** | `anti_nofall` | 낙하 거리 스푸핑(NoFall) 감지 → 가벼운 착지 인챈트 반영 후 실제 낙하 데미지 적용 |
| **이동 (Movement)** | `anti_jesus` | 물/용암 위 수상 보행(Jesus/WaterWalk) 감지 → 위치 복귀 (차가운 걸음·수련잎·Waterlogged 예외) |
| **이동 (Movement)** | `anti_timer` | 클라이언트 틱 가속(Timer, 이동 패킷 빈도 초과) 감지 → 이동 차단 |
| **이동 (Movement)** | `anti_phase` | 고체 벽 관통(Phase/NoClip) 감지 → 이전 위치 복귀 |
| **이동 (Movement)** | `anti_step` | 단일 틱 비정상 상승(Step/HighJump) 감지 → 안전 위치 복귀 |
| **이동 (Movement)** | `anti_elytra` | 폭죽 없는 겉날개 과속/지속 상승(ElytraFly) 감지 → 이동 차단 |
| **전투 (Combat)** | `anti_reach` | 핑 보정 포함 히트박스 최단 거리 초과(Reach) 감지 → 타격 취소 |
| **전투 (Combat)** | `anti_killaura` | 시야각(FOV) 이탈 타격 · 5포인트 벽 너머 타격(WallHit) · 다중 동시 타격(MultiAura) 감지 → 타격 취소 |
| **전투 (Combat)** | `anti_criticals` | 지면 밀착 미세 낙하 패킷(Packet Criticals) 감지 → 타격 취소 (저천장·카펫·반블록 예외) |
| **전투 (Combat)** | `anti_velocity` | 넉백 무시(Anti-KB/Velocity) 감지 (벽 막힘·물·거미줄·사다리 예외) |
| **블록 (Block)** | `anti_fastbreak` | 바닐라 최소 채굴 시간 위반(FastBreak) · 장거리 파괴 · 초당 대량 파괴(Nuker) 감지 → 채굴 취소 (효율·성급함·전달체 힘·특수 도구 반영) |
| **블록 (Block)** | `anti_scaffold` | 발밑 미주시 설치(Silent Scaffold) · 비은신 질주 브릿징 · 공중 설치(AirPlace) 감지 → 설치 취소 |
| **행동 (Action)** | `anti_fastuse` | 비정상 빠른 음식 섭취(FastEat) · 풀차징 단축/연사 활(FastBow) 감지 → 사용/발사 취소 |
| **행동 (Action)** | `anti_invmove` | 상자/인벤토리를 연 채 이동 또는 질주 중 인벤토리 클릭(InvMove) 감지 → 이동 복귀/창 닫기/클릭 취소 |

---

## 🔔 Discord Webhook 알림 & 위반 로그 기록

* **Discord Webhook (`DiscordWebhookManager`)**: 핵 적발, 프리로그인 차단, L7 공격 방어 모드 활성화 시 처벌 수위별 색상 Embed를 비동기로 전송합니다. (`config.yml` → `discord-webhook`)
* **위반 로그 영구 저장 (`ViolationLogManager`)**: 모든 위반 기록을 `plugins/L7DefensePlugin/logs/violations.jsonl`에 비동기 JSONL 형식으로 저장(5MB 자동 로테이션, 메모리 최근 500건 캐시)하며, 인게임에서 `/l7def logs`로 즉시 조회할 수 있습니다.
* **페이지네이션 Admin GUI (`AdminGuiManager`)**: 35개 전체 모듈을 54슬롯 GUI에서 페이지당 27개씩 탐색하며 좌클릭(ON/OFF), 우클릭(`BAN`/`KICK`/`NOTIFY` 순환)으로 실시간 관리합니다.

---

## 📜 명령어 및 권한 (Commands & Permissions)

| 명령어 | 설명 |
|---|---|
| `/l7def` 또는 `/l7def gui` | 35개 방어 모듈 페이지네이션 관리 GUI 열기 |
| `/l7def status` | 현재 차단 IP 수, 누적 방어 횟수, 공격 방어 모드 상태 확인 |
| `/l7def modules` | 전체 35개 모듈의 ON/OFF 상태 및 처벌 수위 목록 출력 |
| `/l7def toggle <모듈>` | 특정 방어 모듈 실시간 ON/OFF 전환 |
| `/l7def penalty <모듈> <BAN\|KICK\|NOTIFY>` | 특정 방어 모듈의 처벌 수위 변경 |
| `/l7def vl [플레이어]` | 플레이어의 현재 안티치트 모듈별 위반 점수(VL) 조회 |
| `/l7def vl reset <플레이어>` | 플레이어의 누적 위반 점수(VL) 및 처벌 쿨다운 초기화 |
| `/l7def logs [플레이어] [개수]` | 최근 위반 로그 인게임 조회 (기본 10건, 최대 100건) |
| `/l7def discord [test]` | Discord Webhook 상태 확인 및 테스트 Embed 전송 |
| `/l7def xray <engine2\|decoy\|clear\|status>` | Paper Engine-Mode 2 적용 및 가짜 광석 허니팟 테스트/관리 |
| `/l7def alert [global]` | 개인 또는 전역 보안 경고 알림 수신 토글 |
| `/l7def unban <IP>` | 차단된 IP 블랙리스트 및 관련 검증 캐시 즉시 해제 |
| `/l7def test <모듈>` | 방어 모듈 및 캡챠 동작 시뮬레이션 테스트 |
| `/l7def reload` | `config.yml` 설정 유효성 검증 및 활성 차단 보존 핫 리로드 |

### 권한 (Permissions)
| 권한 노드 | 기본값 | 설명 |
|---|---|---|
| `l7defense.admin` | `op` | `/l7def` 모든 관리 명령어 실행 및 전체 방어 검사 예외 |
| `l7defense.bypass.anticheat` | `op` | 종합 안티치트 16종 및 허니팟 검사 예외 |
| `l7defense.alerts` | - | 인게임 실시간 보안 경고 알림 수신 |

---

## 🚨 자주 묻는 질문 (FAQ) / 트러블슈팅

**Q. 접속 시 "Ping 기록 없음" 사유로 차단됩니다.**  
A. 프록시(BungeeCord/Velocity) 또는 TCPShield 환경에서는 `/l7def toggle ping` 또는 `config.yml`에서 `dynamic-modules.ping.enabled: false`로 설정하세요.

**Q. 안티치트가 커스텀 아이템/능력 플러그인에서 오탐합니다.**  
A. 모든 안티치트 모듈은 기본 처벌이 `NOTIFY`이므로 정상 유저가 강퇴되지 않습니다. 특정 모듈이 서버 특성과 충돌하면 `/l7def gui`에서 해당 모듈만 끄거나 `config.yml`의 `anti-cheat` 임계치를 조정한 뒤 `/l7def reload` 하세요.

**Q. 리소스팩 캡챠 다운로드에 실패하면 바로 밴당하나요?**  
A. 아니요. 다운로드 실패·타임아웃 등 네트워크 오류는 영구 IP 차단(`BAN`)되지 않으며, 재접속 재시도 유도로 안전하게 처리됩니다.

---

## 📄 라이선스 (License)
이 프로젝트는 [MIT License](LICENSE)에 따라 배포됩니다. 자유롭게 포크하고 서버 방어에 기여해 주세요!
