package app.quiz.memorize;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import app.quiz.R;
import app.quiz.databinding.FragmentMemorizeBinding;

import dagger.hilt.android.AndroidEntryPoint;

import java.util.List;

/**
 * 背题记忆页：搜索框 300ms Handler 防抖 + RecyclerView 只读浏览 +
 * 滚动位置锚点持久化（index + offset，抵抗动态高度变化）。
 */
@AndroidEntryPoint
public class MemorizeFragment extends Fragment {

    private static final long SEARCH_DEBOUNCE_MS = 300;
    private static final String PREF_NAME = "memorize_anchor";

    private FragmentMemorizeBinding binding;
    private MemorizeViewModel viewModel;
    private MemorizeQuestionAdapter adapter;
    private LinearLayoutManager layoutManager;

    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    private final Runnable searchRunnable = this::runSearch;

    private String bankId = "";
    private boolean restoring = false;
    /** 新搜索结果到达后是否回到列表顶部（搜索词变化时置位） */
    private boolean pendingScrollTop = false;
    /** 搜索结果过滤态：该状态下不记录阅读锚点，避免搜索结果下标覆盖题库原锚点。 */
    private boolean searchMode = false;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Bundle args = getArguments();
        bankId = args != null ? args.getString("bankId", "") : "";
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = FragmentMemorizeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        viewModel = new ViewModelProvider(this).get(MemorizeViewModel.class);
        adapter = new MemorizeQuestionAdapter();
        layoutManager = new LinearLayoutManager(requireContext());
        binding.recycler.setLayoutManager(layoutManager);
        binding.recycler.setAdapter(adapter);
        binding.recycler.setItemAnimator(null);
        binding.fastScroll.attach(binding.recycler);

        // 搜索防抖：TextWatcher 触发 300ms 延迟
        binding.searchInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                searchHandler.removeCallbacks(searchRunnable);
                boolean hasText = s != null && s.toString().trim().length() > 0;
                binding.searchClear.setVisibility(s != null && s.length() > 0
                        ? View.VISIBLE
                        : View.GONE);
                if (!hasText) {
                    // 清空输入：无需防抖，立即恢复全量列表
                    runSearch();
                } else {
                    searchHandler.postDelayed(searchRunnable, SEARCH_DEBOUNCE_MS);
                }
            }
        });

        // 一键清除搜索词（清空后由 TextWatcher 立即恢复全量列表）
        binding.searchClear.setOnClickListener(v -> {
            binding.searchInput.setText("");
            binding.searchInput.requestFocus();
        });

        // 键盘「搜索」键：取消防抖立即搜索，并收起键盘让列表获得完整视野
        binding.searchInput.setOnEditorActionListener((v, actionId, event) -> {
            boolean fromIme = actionId == EditorInfo.IME_ACTION_SEARCH;
            boolean fromKey = event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER);
            if (!fromIme && !fromKey)
                return false;
            searchHandler.removeCallbacks(searchRunnable);
            runSearch();
            InputMethodManager imm = (InputMethodManager) requireContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null)
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            v.clearFocus();
            return true;
        });

        // 滚动锚点：仅在滚动停止时记录（首个可见项 index + 偏移）。
        // 不在 onScrolled 每帧保存——快速滚动/拖动句柄时逐帧 apply() 会造成 SP 写入风暴。
        binding.recycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView rv, int newState) {
                if (restoring || newState != RecyclerView.SCROLL_STATE_IDLE)
                    return;
                saveCurrentAnchor();
            }
        });

        viewModel.getItems().observe(getViewLifecycleOwner(), items -> {
            // shortcut 传入空 bankId 时，load 会回退到激活题库；同步真实 ID 后才能读写原锚点
            String loadedBankId = viewModel.getCurrentBankId();
            if (!loadedBankId.isEmpty())
                bankId = loadedBankId;
            String query = viewModel.getActiveQuery();
            boolean searching = query != null && !query.isEmpty();
            if (searchMode && !searching) {
                // 退出搜索：全量列表恢复后回到进入搜索前的阅读位置
                restoring = true;
            }
            searchMode = searching;
            adapter.submitList(items);
            updateCount(query);
            boolean empty = items == null || items.isEmpty();
            boolean showEmpty = empty && !Boolean.TRUE.equals(viewModel.getLoading().getValue());
            binding.emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
            if (showEmpty) {
                playEmptyAnim();
            } else if (binding.emptyAnim.isAnimating()) {
                binding.emptyAnim.pauseAnimation();
            }
            if (pendingScrollTop) {
                pendingScrollTop = false;
                binding.recycler.post(() -> binding.recycler.scrollToPosition(0));
            }
            if (restoring && !empty)
                applyAnchor();
        });
        viewModel.getLoading().observe(getViewLifecycleOwner(), loading -> {
            boolean busy = Boolean.TRUE.equals(loading);
            binding.loadingState.setVisibility(busy ? View.VISIBLE : View.GONE);
            if (busy) {
                if (!binding.loadingAnim.isAnimating())
                    binding.loadingAnim.playAnimation();
            } else if (binding.loadingAnim.isAnimating()) {
                binding.loadingAnim.pauseAnimation();
            }
            binding.recycler.setVisibility(busy ? View.GONE : View.VISIBLE);
            // items 与 loading 均通过 postValue 回调，items 先于 loading 送达，
            // 故在 loading 结束后重算空状态，避免空结果时 emptyState 残留为 GONE。
            if (busy) {
                binding.emptyState.setVisibility(View.GONE);
            } else {
                List<MemorizeViewModel.Item> cur = viewModel.getItems().getValue();
                boolean isEmpty = cur == null || cur.isEmpty();
                binding.emptyState.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
                if (isEmpty) {
                    playEmptyAnim();
                } else if (binding.emptyAnim.isAnimating()) {
                    binding.emptyAnim.pauseAnimation();
                }
            }
        });

        restoring = true;
        viewModel.load(bankId);
    }

    /**
     * 空态动画播放：rawRes 异步加载，组合就绪前 playAnimation 会被 Lottie 内部
     * 忽略；组合未就绪时改走 Factory 加载回调内显式启动，时序确定。
     */
    private void playEmptyAnim() {
        if (binding.emptyAnim.getComposition() != null) {
            if (!binding.emptyAnim.isAnimating())
                binding.emptyAnim.playAnimation();
            return;
        }
        com.airbnb.lottie.LottieCompositionFactory.fromRawRes(requireContext(), R.raw.empty_paper)
                .addListener(composition -> {
                    if (binding == null || !isAdded())
                        return;
                    binding.emptyAnim.setComposition(composition);
                    binding.emptyAnim.playAnimation();
                })
                .addFailureListener(t -> android.util.Log.e("MemorizeFragment", "空态动画加载失败", t));
    }

    /**
     * 旋转 / 分屏尺寸变化时重新绑定列表项：卡片按当前屏幕宽度切换
     * 左题干、右选项与解析的两栏布局（Activity 声明了 configChanges，视图不会重建）。
     */
    @Override
    public void onConfigurationChanged(@NonNull android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (adapter != null)
            adapter.notifyDataSetChanged();
    }

    private void updateCount(String query) {
        if (binding == null)
            return;
        List<MemorizeViewModel.Item> items = viewModel.getItems().getValue();
        int count = items == null ? 0 : items.size();
        binding.countText.setText(query == null || query.isEmpty()
                ? getString(R.string.memorize_count_format, count)
                : getString(R.string.memorize_count_search_format, count));
    }

    private void runSearch() {
        if (viewModel == null || binding == null)
            return;
        String query = binding.searchInput.getText().toString().trim();
        // 搜索词变化时，新结果从第一条开始展示；清空搜索则由观察者恢复原阅读锚点
        pendingScrollTop = !query.isEmpty();
        viewModel.search(query);
    }

    /** 记录当前滚动位置锚点（首个可见项 index + 偏移） */
    private void saveCurrentAnchor() {
        if (binding == null || layoutManager == null)
            return;
        // 搜索过滤态记录的是搜索结果下标，不能覆盖题库的阅读锚点
        if (searchMode)
            return;
        int first = layoutManager.findFirstVisibleItemPosition();
        if (first < 0)
            return;
        View v = layoutManager.findViewByPosition(first);
        saveAnchor(first, v == null ? 0 : v.getTop());
    }

    // —— 滚动锚点（SharedPreferences：index + offset） ——

    private SharedPreferences prefs() {
        return requireContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    private void saveAnchor(int index, int offset) {
        if (bankId.isEmpty())
            return;
        prefs().edit()
                .putInt("idx_" + bankId, index)
                .putInt("off_" + bankId, offset)
                .apply();
    }

    private void applyAnchor() {
        if (bankId.isEmpty()) {
            restoring = false;
            return;
        }
        int index = prefs().getInt("idx_" + bankId, -1);
        int offset = prefs().getInt("off_" + bankId, 0);
        restoring = false;
        if (index < 0 || index >= adapter.getItemCount())
            return;
        binding.recycler.post(() -> {
            if (layoutManager != null && index < adapter.getItemCount())
                layoutManager.scrollToPositionWithOffset(index, offset);
        });
    }

    @Override
    public void onDestroyView() {
        searchHandler.removeCallbacks(searchRunnable);
        // 离开页面兜底补存锚点（滚动中直接返回时 IDLE 回调可能未触发）
        if (!restoring)
            saveCurrentAnchor();
        binding = null;
        super.onDestroyView();
    }
}
