package app.quiz.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 首页 UI 快照模型（类型化 DTO），由 QuizRepository#getUiStateSnapshot() 直接构建。
 */
public class UiState {
    public String userId = "";
    public String activeBankId = "";
    public List<BankUi> banks = new ArrayList<>();
}
