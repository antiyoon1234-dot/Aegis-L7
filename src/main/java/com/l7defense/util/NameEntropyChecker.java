package com.l7defense.util;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 섀넌 엔트로피(Shannon Entropy) 및 휴리스틱 분석을 통한 봇 닉네임 감지기.
 * <p>
 * 정규식으로는 막을 수 없는 완전 무작위 생성 문자열(예: qkwjdi29, xPzLmT)을
 * 문자의 무작위성(엔트로피)과 연속된 자음 갯수로 수학적으로 분석하여 적발합니다.
 */
public final class NameEntropyChecker {

    private static final double LOG2 = Math.log(2);

    // 정규식(v1.3)과의 호환성을 위한 기본 패턴
    private static final Pattern BASIC_BOT_PATTERN = Pattern.compile(
            "^(?:Bot|Slave|Attack)\\d{2,}|^(?:Player|User|Test|Guest)\\d{5,}", Pattern.CASE_INSENSITIVE);

    /**
     * 닉네임이 알고리즘으로 자동 생성된 봇 패턴인지 검사합니다.
     */
    public static boolean isRandomBotName(String name) {
        if (name == null || name.length() < 3 || name.length() > 16) return true;

        // 1. 기본 정규식 검사
        if (BASIC_BOT_PATTERN.matcher(name).find()) return true;

        // 2. 섀넌 엔트로피 검사 (소문자 정규화 후 문자열 복잡도/무작위성 측정)
        // 정상 CamelCase/영문+숫자 닉네임(BlueSky99, KimMinSu05 등) 오탐 방지를 위해 길이 10 이상 & 3.95 초과만 감지
        if (name.length() >= 10) {
            double entropy = calculateShannonEntropy(name.toLowerCase(Locale.ROOT));
            if (entropy > 3.95) return true;
        }

        // 3. 자음 연속 규칙 (연속된 자음 7개 이상일 때만 키보드 난타/랜덤 문자열로 판정)
        if (getMaxConsecutiveConsonants(name) >= 7) return true;

        // 4. 문자와 숫자가 번갈아 나오는 횟수 (지나친 혼합 방지)
        if (getDigitLetterTransitions(name) >= 5) return true;

        return false;
    }

    private static double calculateShannonEntropy(String s) {
        Map<Character, Integer> charCounts = new HashMap<>();
        for (char c : s.toCharArray()) {
            charCounts.put(c, charCounts.getOrDefault(c, 0) + 1);
        }

        double entropy = 0.0;
        int len = s.length();
        for (int count : charCounts.values()) {
            double prob = (double) count / len;
            entropy -= prob * (Math.log(prob) / LOG2);
        }
        return entropy;
    }

    private static int getMaxConsecutiveConsonants(String s) {
        int max = 0;
        int current = 0;
        String lower = s.toLowerCase(Locale.ROOT);
        // 'y'를 모음군에 포함하여 Sky, Rhythm, Sylvia 등의 정상 닉네임 오탐(False Positive) 방지
        for (char c : lower.toCharArray()) {
            if (Character.isLetter(c) && "aeiouy".indexOf(c) == -1) {
                current++;
                if (current > max) max = current;
            } else {
                current = 0;
            }
        }
        return max;
    }

    private static int getDigitLetterTransitions(String s) {
        int transitions = 0;
        Boolean wasDigit = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetterOrDigit(c)) continue;
            boolean isDigit = Character.isDigit(c);
            if (wasDigit != null && wasDigit != isDigit) {
                transitions++;
            }
            wasDigit = isDigit;
        }
        return transitions;
    }
}
