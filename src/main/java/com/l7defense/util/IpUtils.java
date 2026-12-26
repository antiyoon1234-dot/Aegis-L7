package com.l7defense.util;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * IP 주소 정규화 유틸리티.
 * <p>
 * IPv6 주소의 다양한 표기법(축약, 전체 표기)을 통일된 형식으로 변환하여
 * 저장·조회·비교 시 불일치를 방지합니다.
 * <p>
 * 예시:
 * <ul>
 *   <li>{@code 2001:db8::1} → {@code 2001:db8:0:0:0:0:0:1}</li>
 *   <li>{@code ::ffff:192.168.1.1} → {@code 192.168.1.1} (IPv4-mapped)</li>
 *   <li>{@code 127.0.0.1} → {@code 127.0.0.1} (IPv4는 그대로)</li>
 * </ul>
 *
 * <p>{@link InetAddress#getByName(String)}은 IP 문자열 입력 시
 * DNS 조회 없이 로컬 파싱만 수행하므로 성능 영향이 없습니다.</p>
 */
public final class IpUtils {

    private static final Pattern IPV6_HEX_PATTERN = Pattern.compile("^[0-9a-fA-F:.]+$");

    private IpUtils() {
        // 유틸리티 클래스 — 인스턴스화 방지
    }

    /**
     * IP 주소 문자열을 정규화된 형식으로 변환합니다.
     * <p>
     * 파싱 실패 시 원본 문자열을 그대로 반환합니다.
     *
     * @param rawIp 원본 IP 주소 문자열
     * @return 정규화된 IP 주소 문자열
     */
    public static String normalize(String rawIp) {
        if (rawIp == null || rawIp.isBlank()) {
            return rawIp;
        }
        String trimmed = rawIp.trim();
        if (!isLiteral(trimmed)) return rawIp;
        try {
            return InetAddress.getByName(trimmed).getHostAddress();
        } catch (UnknownHostException e) {
            return rawIp;
        }
    }

    public static boolean isLiteral(String value) {
        if (value == null || value.isBlank()) return false;
        // 호스트 이름 또는 잘못된 IPv6 문자열을 InetAddress에 넘기면 동기 DNS 조회(블로킹 DoS)가 발생합니다.
        if (value.indexOf(':') >= 0) {
            return isIpv6Literal(value);
        }
        return isIpv4Literal(value);
    }

    private static boolean isIpv4Literal(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            int num = 0;
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (c < '0' || c > '9') return false;
                num = num * 10 + (c - '0');
            }
            if (num > 255) return false;
        }
        return true;
    }

    private static boolean isIpv6Literal(String value) {
        if (!IPV6_HEX_PATTERN.matcher(value).matches()) return false;
        int doubleColon = value.indexOf("::");
        if (doubleColon >= 0 && value.indexOf("::", doubleColon + 2) >= 0) return false;
        // 단독 콜론으로 시작/종료(예: ":1", "1:") 차단
        if ((value.startsWith(":") && !value.startsWith("::"))
                || (value.endsWith(":") && !value.endsWith("::"))) {
            return false;
        }

        String[] halves = doubleColon >= 0
                ? new String[]{ value.substring(0, doubleColon), value.substring(doubleColon + 2) }
                : new String[]{ value };

        int totalGroups = 0;
        for (int h = 0; h < halves.length; h++) {
            String half = halves[h];
            if (half.isEmpty()) continue;
            String[] parts = half.split(":", -1);
            for (int i = 0; i < parts.length; i++) {
                String part = parts[i];
                if (part.isEmpty()) return false;
                boolean isLastOverall = (h == halves.length - 1) && (i == parts.length - 1);
                if (part.indexOf('.') >= 0) {
                    if (!isLastOverall || !isIpv4Literal(part)) return false;
                    totalGroups += 2;
                } else {
                    if (part.length() > 4) return false;
                    for (int j = 0; j < part.length(); j++) {
                        char c = part.charAt(j);
                        boolean hex = (c >= '0' && c <= '9')
                                || (c >= 'a' && c <= 'f')
                                || (c >= 'A' && c <= 'F');
                        if (!hex) return false;
                    }
                    totalGroups++;
                }
            }
        }
        return doubleColon >= 0 ? totalGroups < 8 : totalGroups == 8;
    }

    /**
     * IP 주소 문자열 Set의 모든 요소를 정규화합니다.
     *
     * @param ips 원본 IP 주소 Set
     * @return 정규화된 IP 주소로 구성된 새 Set
     */
    public static Set<String> normalizeAll(Set<String> ips) {
        if (ips == null || ips.isEmpty()) return Set.of();
        return ips.stream()
                .filter(java.util.Objects::nonNull)
                .map(IpUtils::normalize)
                .collect(Collectors.toSet());
    }

    /** Player에서 null-safe IP 추출 */
    public static String getIp(org.bukkit.entity.Player player) {
        return player == null ? "unknown" : getIp(player.getAddress());
    }

    /** InetSocketAddress에서 null-safe IP 추출 */
    public static String getIp(java.net.InetSocketAddress address) {
        if (address == null) return "unknown";
        if (address.getAddress() != null) return normalize(address.getAddress().getHostAddress());
        String host = address.getHostString();
        return (host != null && !host.isBlank()) ? normalize(host) : "unknown";
    }
}
