package com.fongmi.android.tv.ui.fragment;

import android.graphics.Color;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.MenuProvider;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Collect;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.databinding.FragmentCollectBinding;
import com.fongmi.android.tv.model.ResultScore;
import com.fongmi.android.tv.model.SiteReorderGate;
import com.fongmi.android.tv.model.StreamSpeed;
import com.fongmi.android.tv.model.SiteViewModel;
import com.fongmi.android.tv.model.VodStreamProbe;
import com.fongmi.android.tv.player.ListPreloader;
import com.fongmi.android.tv.setting.ListPreloadSetting;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.activity.FolderActivity;
import com.fongmi.android.tv.ui.activity.VideoActivity;
import com.fongmi.android.tv.ui.adapter.CollectAdapter;
import com.fongmi.android.tv.ui.adapter.SearchAdapter;
import com.fongmi.android.tv.ui.base.BaseFragment;
import com.fongmi.android.tv.ui.custom.CustomScroller;
import com.fongmi.android.tv.ui.dialog.SortModeDialog;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ResUtil;

import java.util.ArrayList;
import java.util.List;

public class CollectFragment extends BaseFragment implements MenuProvider, CollectAdapter.OnClickListener, SearchAdapter.OnClickListener, CustomScroller.Callback {

    /** The site list must stay quiet this long before it is re-sorted, so it never moves mid-tap. */
    private static final long REORDER_QUIET_MS = 700;
    private static final long REORDER_INTERVAL_MS = 2500;
    private static final int REORDER_MAX = 2;
    /** Results are re-sorted on the same principle: quiet, bounded, and never under a finger. */
    private static final long SORT_QUIET_MS = 900;
    private static final long SORT_INTERVAL_MS = 2000;
    private static final int SORT_MAX = 4;

    private FragmentCollectBinding mBinding;
    private CollectAdapter mCollectAdapter;
    private SearchAdapter mSearchAdapter;
    private CustomScroller mScroller;
    private SiteViewModel mViewModel;
    private List<Site> mSites;
    /** Anti-jump policy: a bounded reorder after results settle, never after the user touches the list. */
    private final SiteReorderGate mReorderGate = new SiteReorderGate(SystemClock::elapsedRealtime, REORDER_QUIET_MS, REORDER_INTERVAL_MS, REORDER_MAX);
    private final Runnable mReorderTask = this::reorderSites;
    /** Same policy for the result list, whose order depends on measurements that land later. */
    private final SiteReorderGate mSortGate = new SiteReorderGate(SystemClock::elapsedRealtime, SORT_QUIET_MS, SORT_INTERVAL_MS, SORT_MAX);
    private final Runnable mSortTask = this::sortItems;
    /** Search results accumulated in arrival order, used to pick each site's first result. */
    private final List<Vod> mPreloadTargets = new ArrayList<>();
    private ResultScore.Mode mMode = ResultScore.Mode.COMPOSITE;

    public static CollectFragment newInstance(String keyword) {
        Bundle args = new Bundle();
        args.putString("keyword", keyword);
        CollectFragment fragment = new CollectFragment();
        fragment.setArguments(args);
        return fragment;
    }

    private String getKeyword() {
        return getArguments().getString("keyword");
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return mBinding = FragmentCollectBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initMenu() {
        if (isHidden()) return;
        AppCompatActivity activity = (AppCompatActivity) requireActivity();
        activity.setSupportActionBar(mBinding.toolbar);
        activity.getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        activity.addMenuProvider(this, getViewLifecycleOwner(), Lifecycle.State.RESUMED);
        activity.setTitle(getKeyword());
    }

    @Override
    protected void initView() {
        mMode = Setting.getSearchSort();
        mReorderGate.reset();
        mSortGate.reset();
        VodStreamProbe.cancel();
        mScroller = new CustomScroller(this);
        setRecyclerView();
        setViewModel();
        setSites();
        setWidth();
        search();
    }

    @Override
    protected void initEvent() {
        mBinding.toolbar.setOnClickListener(v -> {
            Bundle result = new Bundle();
            result.putBoolean("edit", true);
            getParentFragmentManager().setFragmentResult("result", result);
            getParentFragmentManager().popBackStack();
        });
    }

    private void setRecyclerView() {
        // A touch anywhere on the site column freezes its order for good.
        mBinding.collect.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) freezeReorder();
                return false;
            }
        });
        // Touching or scrolling the results freezes their order too: the list must not jump under a
        // finger that is about to tap an item, nor while it is being read.
        mBinding.recycler.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) freezeSort();
                return false;
            }
        });
        mBinding.recycler.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (dy != 0) freezeSort();
            }
        });
        mBinding.collect.setItemAnimator(null);
        mBinding.collect.setHasFixedSize(true);
        mBinding.collect.setAdapter(mCollectAdapter = new CollectAdapter(this));
        mBinding.recycler.setHasFixedSize(true);
        mBinding.recycler.addOnScrollListener(mScroller);
        mBinding.recycler.setAdapter(mSearchAdapter = new SearchAdapter(this));
        ((GridLayoutManager) (mBinding.recycler.getLayoutManager())).setSpanCount(getCount());
    }

    private void setViewModel() {
        mViewModel = new ViewModelProvider(this).get(SiteViewModel.class).init();
        mViewModel.getSearch().observe(this, this::setCollect);
        mViewModel.getSearchState().observe(this, this::setSearchState);
        mViewModel.getResult().observe(this, this::setSearch);
    }

    private void setSearchState(SiteViewModel.SearchState state) {
        if (state == SiteViewModel.SearchState.EMPTY) Notify.show(R.string.search_empty);
        else if (state == SiteViewModel.SearchState.FAILED) Notify.show(R.string.search_node_failed);
        // Once the batch settles, warm the first result of the top N sites so tapping one opens
        // its detail and plays the first episode without a spider round trip.
        if (state == SiteViewModel.SearchState.HAS_RESULTS) {
            ListPreloader.preloadSearch(mPreloadTargets, ListPreloadSetting.getSearchSites());
            scheduleReorder();
        }
    }

    /** Restarts the quiet timer; the list is only re-sorted once results stop arriving. */
    private void scheduleReorder() {
        App.removeCallbacks(mReorderTask);
        App.post(mReorderTask, REORDER_QUIET_MS);
    }

    /** Once the user touches the site list its order is frozen, so a tap can never hit a moved item. */
    private void freezeReorder() {
        mReorderGate.freeze();
        App.removeCallbacks(mReorderTask);
    }

    /** Sorts the site chips fastest-first; the "全部" tab is pinned at index 0. */
    private void reorderSites() {
        if (mReorderGate.isFrozen()) return;
        if (!mReorderGate.canReorder()) {
            if (mReorderGate.reorders() < REORDER_MAX) scheduleReorder();
            return;
        }
        List<Collect> items = new ArrayList<>(mCollectAdapter.getItems());
        if (items.size() <= 1) return;
        List<Collect> sorted = new ArrayList<>(items.subList(0, 1));
        List<Collect> sites = new ArrayList<>(items.subList(1, items.size()));
        sites.sort((left, right) -> StreamSpeed.compare(left.getSite().getKey(), right.getSite().getKey()));
        sorted.addAll(sites);
        mReorderGate.onReordered();
        mCollectAdapter.setItems(sorted);
    }

    private void setSites() {
        mSites = VodConfig.get().getSites().stream().filter(Site::isSearchable).toList();
    }

    private void setWidth() {
        int width = 0;
        int space = ResUtil.dp2px(48);
        int maxWidth = ResUtil.getScreenWidth() / (getCount() + 1) - ResUtil.dp2px(40);
        for (Site site : mSites) width = Math.max(width, ResUtil.getTextWidth(site.getName(), 14));
        int contentWidth = width + space;
        int minWidth = ResUtil.dp2px(120);
        int finalWidth = Math.max(minWidth, Math.min(contentWidth, maxWidth));
        ViewGroup.LayoutParams params = mBinding.collect.getLayoutParams();
        params.width = finalWidth;
        mBinding.collect.setLayoutParams(params);
    }

    private void search() {
        if (mSites.isEmpty()) return;
        mCollectAdapter.setItems(List.of(Collect.all()), () -> mViewModel.searchContent(mSites, getKeyword(), false));
    }

    private int getCount() {
        int count = ResUtil.isLand(requireActivity()) ? 2 : 1;
        if (ResUtil.isPad()) count++;
        return count;
    }

    private void setCollect(Result result) {
        if (result == null || result.getList().isEmpty()) return;
        if (mCollectAdapter.getPosition() == 0) mSearchAdapter.addAll(result.getList());
        mCollectAdapter.add(Collect.create(result.getList()));
        mCollectAdapter.add(result.getList());
        mPreloadTargets.addAll(result.getList());
        mReorderGate.onListChanged();
        scheduleReorder();
        // Measure the new results' quality and speed; the list is re-sorted once they land.
        mSortGate.onListChanged();
        VodStreamProbe.probe(result.getList(), this::onProbeSettled);
    }

    /** A measurement landed: try one more reorder (the gate bounds it, and a touch freezes it). */
    private void onProbeSettled() {
        scheduleReorder();
        scheduleSort();
    }

    private void setSearch(Result result) {
        if (result == null) return;
        mScroller.endLoading(result);
        boolean same = !result.getList().isEmpty() && mCollectAdapter.getActivated().getSite().equals(result.getVod().getSite());
        if (same) mCollectAdapter.getActivated().getList().addAll(result.getList());
        if (same) mSearchAdapter.addAll(result.getList());
    }

    // ------------------------------------------------------------------ result sorting

    /** Re-arms the quiet timer; measurements arrive one result at a time, so the list waits. */
    private void scheduleSort() {
        if (mSortGate.isFrozen()) return;
        App.removeCallbacks(mSortTask);
        App.post(mSortTask, SORT_QUIET_MS);
    }

    /** The user touched or scrolled the results: their current order stays. */
    private void freezeSort() {
        mSortGate.freeze();
        App.removeCallbacks(mSortTask);
    }

    /** Re-sorts the visible results by the current mode, within the anti-jump budget. */
    private void sortItems() {
        if (mSortGate.isFrozen()) return;
        if (!mSortGate.canReorder()) {
            if (mSortGate.reorders() < SORT_MAX) scheduleSort();
            return;
        }
        mSortGate.onReordered();
        mSearchAdapter.setItems(sorted(activated()));
    }

    /** The list currently shown on the right, or an empty list before any site has answered. */
    private List<Vod> activated() {
        return mCollectAdapter.getItemCount() == 0 ? new ArrayList<>() : mCollectAdapter.getActivated().getList();
    }

    /**
     * A sorted copy of {@code items}: probed results first, then whatever the current mode ranks
     * highest. Ties keep arrival order (the sort is stable), so unmeasured results stay usable.
     */
    private List<Vod> sorted(List<Vod> items) {
        List<Vod> copy = new ArrayList<>(items);
        if (copy.size() < 2) return copy;
        copy.sort((left, right) -> ResultScore.compare(mMode, key(left), key(right)));
        return copy;
    }

    private static String key(Vod vod) {
        return ResultScore.key(vod.getSiteKey(), vod.getId());
    }

    private void setMode(ResultScore.Mode mode) {
        if (mMode == mode) return;
        mMode = mode;
        Setting.putSearchSort(mode);
        mSortGate.reset();
        requireActivity().invalidateOptionsMenu();
        mSearchAdapter.setItems(sorted(activated()), () -> mBinding.recycler.scrollToPosition(0));
    }

    private void showSortDialog() {
        SortModeDialog.show(requireActivity(), mMode, this::setMode);
    }

    /** The current mode's name, tinted white to match the toolbar title over the dark header. */
    private CharSequence getSortLabel() {
        SpannableString label = new SpannableString(SortModeDialog.label(mMode));
        label.setSpan(new ForegroundColorSpan(Color.WHITE), 0, label.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    @Override
    public void onItemClick(int position, Collect item) {
        freezeReorder();
        mSearchAdapter.setItems(sorted(item.getList()), () -> mBinding.recycler.scrollToPosition(0));
        mCollectAdapter.setSelected(position);
        mScroller.setPage(item.getPage());
    }

    @Override
    public void onItemClick(Vod item) {
        if (item.isFolder()) FolderActivity.start(requireActivity(), item.getSiteKey(), Result.folder(item));
        else VideoActivity.collect(requireActivity(), item.getSiteKey(), item.getId(), item.getName(), item.getPic());
    }

    @Override
    public boolean onLoadMore(String page) {
        Collect activated = mCollectAdapter.getActivated();
        if ("all".equals(activated.getSite().getKey())) return false;
        mViewModel.searchContent(activated.getSite(), getKeyword(), false, page);
        activated.setPage(Integer.parseInt(page));
        return true;
    }

    @Override
    public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
        menuInflater.inflate(R.menu.menu_collect, menu);
    }

    @Override
    public void onPrepareMenu(@NonNull Menu menu) {
        MenuItem item = menu.findItem(R.id.action_sort);
        if (item != null) item.setTitle(getSortLabel());
    }

    @Override
    public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
        if (menuItem.getItemId() == android.R.id.home) requireActivity().getOnBackPressedDispatcher().onBackPressed();
        if (menuItem.getItemId() == R.id.action_sort) showSortDialog();
        return true;
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (hidden) requireActivity().removeMenuProvider(this);
        else initMenu();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mViewModel.stopSearch();
        ListPreloader.cancel();
        VodStreamProbe.cancel();
        App.removeCallbacks(mReorderTask);
        App.removeCallbacks(mSortTask);
        requireActivity().removeMenuProvider(this);
    }
}
