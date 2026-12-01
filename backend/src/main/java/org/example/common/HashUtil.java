package org.example.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * 摘要工具：令牌标识、AI 结果缓存键、知识内容指纹统一走这里。
 */
public final class HashUtil {

    private HashUtil() {
    }

    /** SHA-256 十六进制小写摘要。 */
    public static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("摘要计算失败", e);
        }
    }

    /**
     * 知识内容指纹：title + "\n" + content，null 按空串处理。
     *
     * 录入侧（KnowledgeService，算本次内容）与向量化侧（VectorTaskWorker，算已入库内容）
     * 必须用同一套算法，否则对账会永远判定「向量落后」。刻意只放在这里一处：
     * 这个公式改动会让历史 content_hash 全部失效。
     */
    public static String knowledgeContentHash(String title, String content) {
        return sha256((title == null ? "" : title) + "\n" + (content == null ? "" : content));
    }
}
