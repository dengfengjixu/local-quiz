package app.quiz.data.util;

import java.util.UUID;
import java.util.regex.Pattern;

/** 题库 uuid 统一入口：题库包必须携带标准 UUIDv4，导入端只校验不生成（来自 manifest）。 */
public final class BankUuids {
    /** RFC 9562 UUIDv4 规范文本：版本位固定 4，变体位为 8/9/a/b；大小写均可。 */
    private static final Pattern UUID_V4_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}"
                    + "-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$");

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

    /** 是否为标准 UUIDv4 文本（允许首尾空白与大写）。 */
    public static boolean isValidUuidV4(String uuid) {
        String normalized = normalize(uuid);
        return normalized != null && UUID_V4_PATTERN.matcher(normalized).matches();
    }

    /**
     * 校验 UUIDv4 并返回小写规范形式；为空或格式不符时抛 IllegalArgumentException。
     * 导入题库与建库统一经此入口，保证库内 uuid 均为 36 位小写 canonical 文本。
     */
    public static String requireUuidV4(String uuid) {
        String normalized = normalize(uuid);
        if (normalized == null) {
            throw new IllegalArgumentException("题库缺少 uuid");
        }
        if (!UUID_V4_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException("题库 uuid 必须为标准 UUIDv4"
                    + "（xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx）：" + normalized);
        }
        return UUID.fromString(normalized).toString();
    }

    /** 生成新的随机 UUIDv4（仅用于自测与工具脚本，不替代 manifest 中的正式 uuid）。 */
    public static String newUuid() {
        return UUID.randomUUID().toString();
    }
}
