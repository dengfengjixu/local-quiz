package app.quiz.data.util;

import java.util.UUID;

/**
 * 题库 uuid 统一入口：每个题库都必须有非空 uuid。
 * 新题库的 uuid 来自题库包 manifest，导入端只校验不生成。
 */
public final class BankUuids {

    private BankUuids() {
    }

    /** 去掉首尾空白；空串视为没有 uuid，返回 null。 */
    public static String normalize(String uuid) {
        if (uuid == null) {
            return null;
        }
        String trimmed = uuid.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 生成新的随机 uuid（仅用于自测与工具脚本，不替代 manifest 中的正式 uuid）。 */
    public static String newUuid() {
        return UUID.randomUUID().toString();
    }
}
