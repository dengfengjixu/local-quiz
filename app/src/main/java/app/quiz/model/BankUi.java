package app.quiz.model;

/** 题库 UI 模型（由 QuizRepository#getUiStateSnapshot 直接构建，无需 JSON 反序列化） */
public class BankUi {
    public String bankId = "";
    public String name = "";
    public String category = "";
    public int questionCount;
    public int doneCount;
    public int wrongCount;
    public ModeProgress sequential = ModeProgress.empty();
    public ModeProgress weighted = ModeProgress.empty();

    public boolean isActive(String activeBankId) {
        return bankId != null && bankId.equals(activeBankId);
    }
}
