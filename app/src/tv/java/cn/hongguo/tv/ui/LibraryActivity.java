package cn.hongguo.tv.ui;

import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.account.AccountApi;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.LibraryRepository;
import cn.hongguo.tv.cache.Reservations;
import cn.hongguo.tv.cache.WatchRecord;

/** Account-isolated history with honest dates, resumable positions and bounded UI pages. */
public class LibraryActivity extends TvActivity {
    public static Intent intent(android.content.Context context,boolean favorites){return new Intent(context,LibraryActivity.class).putExtra("favorites",favorites);}
    /** 预约：和手机「我的 · 预约」同一份账号数据，只读。 */
    public static Intent reservations(android.content.Context context){return new Intent(context,LibraryActivity.class).putExtra("reservations",true);}
    private LibraryRepository library;
    private LinearLayout content,root;
    private TextView summary,sync;
    private EditText search;
    private ScrollView scroll;
    private View firstRecordAction;
    private boolean favorites;
    private boolean reservations;
    /** 删除模式：顶部右侧点「删除」后，每张卡片出现删除标记，点哪张删哪张。 */
    private boolean deleteMode;
    private TextView deleteToggle;
    private LinearLayout controlsRow,pagingRow;
    private final List<Reservations.Item> reserveItems=new ArrayList<>();
    private String reserveError="";
    private boolean reserveLoading;
    private int reserveOffset;
    private static final int RESERVE_PAGE=8;
    /** 已加载的条数：焦点走到最后一行时再追加一页，不再用上一页/下一页按钮。 */
    private int loaded=PAGE_SIZE;
    private int lastTotal;
    private View lastRowView;
    private String query="",currentOwner="";
    private static final int PAGE_SIZE=24;
    private final android.os.Handler ui=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refresh=this::render;
    private final Runnable searched=()->{loaded=PAGE_SIZE;render();};
    private final java.util.Set<String> requestedMetadata=new java.util.HashSet<>();

    @Override protected void onCreate(Bundle saved){
        try{
            super.onCreate(saved);
            library=LibraryRepository.get(this);
            favorites=getIntent().getBooleanExtra("favorites",false);
            reservations=getIntent().getBooleanExtra("reservations",false);
            if(saved!=null){loaded=Math.max(PAGE_SIZE,saved.getInt("loaded",PAGE_SIZE));query=saved.getString("query","");}
            buildUi();
            if(reservations){controlsRow.setVisibility(View.GONE);pagingRow.setVisibility(View.GONE);loadReservations();}
            render();
        }catch(Throwable error){
            if(cn.hongguo.tv.BuildConfig.DEBUG){
                try(java.io.FileWriter writer=new java.io.FileWriter(
                        new java.io.File(getExternalFilesDir(null),"tv-crash.log"),false)){
                    writer.write(error.getClass().getName()+": "+error.getMessage()+"\n");
                    for(StackTraceElement line:error.getStackTrace()) writer.write("  at "+line+"\n");
                }catch(Exception ignored){}
            }
            throw error;
        }
    }
    private void buildUi(){
        root=TvUi.column(this);root.setBackgroundColor(TvUi.BG);root.setPadding(dp(48),dp(28),dp(48),dp(24));
        LinearLayout header=TvUi.header(this,reservations?"我的预约":favorites?"我的追剧":"观看历史");sync=TvUi.button(this,"同步手机记录",false,()->library.sync(true));sync.setTag("library-sync");
        TextView searchToggle=TvUi.button(this,"搜索",false,()->{boolean show=controlsRow.getVisibility()!=View.VISIBLE;controlsRow.setVisibility(show?View.VISIBLE:View.GONE);if(show)search.requestFocus();});
        searchToggle.setTag("library-search-toggle");
        LinearLayout.LayoutParams toggleLp=new LinearLayout.LayoutParams(dp(96),dp(44));
        toggleLp.setMargins(0,0,dp(12),0);
        header.addView(searchToggle,toggleLp);
        header.addView(sync);
        deleteToggle=TvUi.button(this,"删除",false,()->{deleteMode=!deleteMode;render();});
        deleteToggle.setTag("library-delete-toggle");
        LinearLayout.LayoutParams deleteLp=new LinearLayout.LayoutParams(dp(96),dp(44));
        deleteLp.setMargins(dp(12),0,0,0);
        header.addView(deleteToggle,deleteLp);
        root.addView(header);
        summary=TvUi.text(this,"",14,TvUi.DIM);summary.setPadding(0,dp(14),0,dp(18));root.addView(summary);
        controlsRow=TvUi.row(this);LinearLayout controls=controlsRow;
        search=new EditText(this);search.setId(View.generateViewId());search.setTag("history-search");search.setSingleLine(true);search.setHint(favorites?"搜索追剧作品":"搜索全部观看历史");search.setTextSize(16);search.setTextColor(TvUi.TEXT);search.setHintTextColor(TvUi.DIM);search.setPadding(dp(16),0,dp(16),0);search.setBackground(TvFocus.stateBg(this,12,TvUi.SURFACE,0xFF263750,0xFF324259,TvUi.ACCENT));search.setText(query);controls.addView(search,new LinearLayout.LayoutParams(0,dp(46),1));
        TextView clear=TvUi.button(this,"清空搜索",false,()->search.setText(""));LinearLayout.LayoutParams clearLp=new LinearLayout.LayoutParams(dp(112),dp(44));clearLp.setMargins(dp(12),0,0,0);controls.addView(clear,clearLp);root.addView(controls);
        controlsRow.setVisibility(View.GONE);
        search.setOnEditorActionListener((v,action,event)->{hideKeyboard();ui.removeCallbacks(searched);loaded=PAGE_SIZE;render();if(firstRecordAction!=null)firstRecordAction.requestFocus();return true;});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){query=s.toString();ui.removeCallbacks(searched);ui.postDelayed(searched,200);}public void afterTextChanged(Editable s){}});
        scroll=new ScrollView(this);scroll.setFocusable(false);scroll.setVerticalScrollBarEnabled(false);scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);content=TvUi.column(this);content.setPadding(0,dp(14),0,dp(10));scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        pagingRow=TvUi.row(this);
        pagingRow.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        pagingRow.addView(TvUi.text(this,"记录保存在本机 · 联网后自动同步",13,TvUi.DIM));
        pagingRow.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        root.addView(pagingRow);
        // 焦点走到列表最后一行时自动加载下一页（不再有上一页/下一页按钮）。
        scroll.getViewTreeObserver().addOnGlobalFocusChangeListener((before,now)->{
            if(now==null||lastRowView==null||loaded>=lastTotal)return;
            if(now.getParent()!=lastRowView)return;
            final int at=loaded;
            content.post(()->{if(!isDestroyed()&&loaded==at&&loaded<lastTotal){loaded+=PAGE_SIZE;render();}});
        });
        setContentView(root);sync.requestFocus();
    }
    private void render(){
        if(isDestroyed()||content==null)return;
        if(deleteToggle!=null)deleteToggle.setText(deleteMode?"完成":"删除");
        if(reservations){renderReservations();return;}
        String owner=library.owner();if(!currentOwner.equals(owner)){loaded=PAGE_SIZE;currentOwner=owner;requestedMetadata.clear();}
        View old=getCurrentFocus();Object tag=old==null?null:old.getTag();boolean contained=isWithin(old,content);int scrollY=scroll.getScrollY();
        content.removeAllViews();sync.setText(library.syncing()?"正在同步…":"同步手机记录");sync.setEnabled(Account.load(this).loggedIn()&&!library.syncing());
        List<List<View>> focus=new ArrayList<>();int total;
        if(favorites){List<Api.Series> all=library.store().favorites(owner);List<Api.Series> filtered=new ArrayList<>();for(Api.Series s:all)if(query.isEmpty()||s.title.toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))||s.seriesId.equals(query))filtered.add(s);total=filtered.size();
            List<Api.Series> page=filtered.subList(0,Math.min(total,loaded));for(int from=0;from<page.size();from+=5){LinearLayout row=TvUi.row(this);row.setGravity(android.view.Gravity.TOP);List<View> cells=new ArrayList<>();for(int i=0;i<5;i++){if(from+i>=page.size()){row.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));continue;}Api.Series s=page.get(from+i);View card=favoriteCard(s);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(138),-2);p.setMargins(0,0,i==4?0:dp(14),dp(14));row.addView(card,p);cells.add(card);}content.addView(row);focus.add(cells);}
        }else{
            total=library.store().count(owner,query);List<WatchRecord> rows=library.store().page(owner,query,0,Math.min(total,loaded));String group="";List<WatchRecord> needMeta=new ArrayList<>();List<WatchRecord> groupRows=new ArrayList<>();
            for(WatchRecord record:rows){String date=date(record.watchedAt);if(!date.equals(group)){group=date;TextView title=TvUi.heading(this,date,18);title.setPadding(0,dp(14),0,dp(12));content.addView(title);}
                groupRows.add(record);
                if((record.title.isEmpty()||record.cover.isEmpty())&&requestedMetadata.add(record.seriesId))needMeta.add(record);
                boolean lastInGroup=groupRows.size()%5==0||record==rows.get(rows.size()-1);
                if(lastInGroup){List<View> cells=new ArrayList<>();LinearLayout cardRow=TvUi.row(this);cardRow.setGravity(android.view.Gravity.TOP);
                    for(WatchRecord item:groupRows){View card=historyCard(item);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(138),-2);p.setMargins(0,0,dp(14),dp(14));cardRow.addView(card,p);cells.add(card);}
                    content.addView(cardRow);focus.add(cells);groupRows.clear();}
            }
            if(!needMeta.isEmpty())library.enrich(needMeta);
        }
        String count=total+" 部作品"+(loaded<total?" · 已加载 "+Math.min(loaded,total)+" / "+total:"");
        summary.setText((Account.load(this).loggedIn()?"本机与云端记录":"本机记录 · 登录可同步手机进度")+" · "+count+(!library.error().isEmpty()?"\n"+library.error():""));
        if(total==0){LinearLayout empty=TvUi.column(this);empty.setPadding(dp(28),dp(40),dp(28),dp(36));empty.setBackground(TvFocus.round(this,18,TvUi.SURFACE,0,0));empty.addView(TvUi.heading(this,!query.isEmpty()?"没有找到匹配的作品":favorites?"把想看的故事留下来":"你的故事从这里开始",26));TextView hint=TvUi.text(this,!query.isEmpty()?"换个剧名或关键词试试。":favorites?"在剧集详情选择加入追剧，就能从这里快速找到。":"播放后会自动保存集数、位置和观看时间，记录不会因为数量多而被截断。",16,TvUi.DIM);hint.setPadding(0,dp(14),0,dp(20));empty.addView(hint);TextView action=TvUi.button(this,query.isEmpty()?"去发现好剧":"清空搜索",true,()->{if(!query.isEmpty())search.setText("");else finish();});empty.addView(action);content.addView(empty);focus.add(java.util.Collections.singletonList(action));}
        TvFocus.linkRows(focus);firstRecordAction=focus.isEmpty()?null:focus.get(0).get(0);
        lastRowView=(total>0&&!focus.isEmpty())?(View)focus.get(focus.size()-1).get(0).getParent():null;
        lastTotal=total;
        if(!focus.isEmpty()){for(View v:focus.get(0))v.setNextFocusUpId(search.getId());List<View> last=focus.get(focus.size()-1);boolean more=loaded<total;for(View v:last)v.setNextFocusDownId(more?v.getId():focus.get(0).get(0).getId());search.setNextFocusDownId(focus.get(0).get(0).getId());}
        content.post(()->{if(isDestroyed())return;if(contained&&tag!=null){View restored=content.findViewWithTag(tag);if(restored!=null)restored.requestFocus();else if(!focus.isEmpty())focus.get(0).get(0).requestFocus();}scroll.scrollTo(0,scrollY);});

    }
    /** 历史卡片：海报 + 删除模式下的删除标记 + 多行剧名 + 底部进度条，宽度就是海报宽度。 */
    private View historyCard(WatchRecord r){
        LinearLayout card=TvUi.column(this);
        card.setId(View.generateViewId());
        card.setTag("history:"+r.seriesId);
        card.setPadding(dp(6),dp(6),dp(6),dp(8));
        TvFocus.applyCard(card,this,12);

        FrameLayout posterBox=new FrameLayout(this);
        posterBox.addView(TvUi.poster(this,r.cover,126,134));
        if(deleteMode)posterBox.addView(deleteBadge("remove:"+r.seriesId,r.title),deleteLp());
        card.addView(posterBox,new LinearLayout.LayoutParams(dp(126),dp(134)));

        TextView title=TvUi.heading(this,r.title.isEmpty()?"旧版记录":r.title,14);
        // 统一按 3 行占位：不管标题 1 行还是 3 行，卡片高度都一样，列表齐整。
        title.setMaxLines(3);
        title.setMinLines(3);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(dp(2),dp(4),dp(2),0);
        card.addView(title,new LinearLayout.LayoutParams(dp(126),-2));

        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgress(r.duration>0?(int)Math.max(0,Math.min(1000,r.position*1000f/r.duration)):0);
        bar.setVisibility(r.duration>0?View.VISIBLE:View.INVISIBLE);
        LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(dp(126),dp(3));
        barLp.setMargins(dp(2),dp(4),dp(2),0);
        card.addView(bar,barLp);


        card.setContentDescription((r.title.isEmpty()?r.seriesId:r.title)+"，第 "+r.episode+" 集");
        card.setOnClickListener(v->{
            if(deleteMode){confirmDelete("观看记录",r.title.isEmpty()?r.seriesId:r.title,()->{library.store().remove(library.owner(),r.seriesId);afterDelete();});return;}
            Api.Series s=new Api.Series();s.seriesId=r.seriesId;s.title=r.title.isEmpty()?"继续观看":r.title;s.cover=r.cover;s.episodeCount=r.total;SeriesDialog.show(this,s,library);
        });
        return card;
    }
    private View favoriteCard(Api.Series s){
        LinearLayout card=TvUi.column(this);card.setId(View.generateViewId());card.setTag("favorite:"+s.seriesId);card.setPadding(dp(8),dp(8),dp(8),dp(12));TvFocus.applyCard(card,this,12);
        FrameLayout posterBox=new FrameLayout(this);
        posterBox.addView(TvUi.poster(this,s.cover,126,134));
        if(deleteMode)posterBox.addView(deleteBadge("remove:"+s.seriesId,s.title),deleteLp());
        card.addView(posterBox,new LinearLayout.LayoutParams(dp(126),dp(134)));
        TextView title=TvUi.heading(this,s.title.isEmpty()?"已追剧":s.title,14);title.setMaxLines(3);title.setMinLines(3);title.setEllipsize(android.text.TextUtils.TruncateAt.END);title.setPadding(dp(4),dp(8),dp(4),0);card.addView(title,new LinearLayout.LayoutParams(dp(126),-2));WatchRecord r=library.store().find(library.owner(),s.seriesId);TextView count=TvUi.text(this,r==null?(s.episodeCount>0?s.episodeCount+" 集":"已追剧"):"看到第 "+r.episode+" 集",11,TvUi.ACCENT);
        count.setSingleLine();count.setEllipsize(android.text.TextUtils.TruncateAt.END);count.setPadding(dp(2),dp(4),dp(2),0);card.addView(count,new LinearLayout.LayoutParams(dp(126),-2));
        card.setOnClickListener(v->{
            if(deleteMode){confirmDelete("追剧",s.title.isEmpty()?"已追剧":s.title,()->library.favorite(s,false,result->{if(!result.ok())android.widget.Toast.makeText(this,"取消追剧失败："+result.error,android.widget.Toast.LENGTH_SHORT).show();afterDelete();}));return;}
            SeriesDialog.show(this,s,library);
        });
        return card;
    }
    private TextView deleteBadge(String tag,String title){
        TextView delete=new TextView(this);
        delete.setText("✕");
        delete.setTextSize(14);
        delete.setTextColor(0xFF101010);
        delete.setGravity(Gravity.CENTER);
        delete.setBackground(TvFocus.round(this,13,0xF2FFFFFF,0x66000000,1));
        delete.setFocusable(false);
        delete.setFocusableInTouchMode(false);
        delete.setClickable(true);
        delete.setTag(tag);
        delete.setContentDescription("删除 "+title);
        return delete;
    }
    private FrameLayout.LayoutParams deleteLp(){
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(26),dp(26),Gravity.TOP|Gravity.RIGHT);
        lp.setMargins(0,dp(4),dp(4),0);
        return lp;
    }
    /** 删除确认：点卡片（含右上角 ✕）后先确认再删。取消后把焦点还给原来的卡片。 */
    private void confirmDelete(String what,String title,Runnable action){
        final View before=getCurrentFocus();
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this)
                .setTitle("删除这条"+what+"？").setMessage(title)
                .setNegativeButton("取消",null)
                .setPositiveButton("删除",(d,w)->action.run()).create();
        dialog.setOnDismissListener(d->{if(before!=null&&before.getParent()!=null)before.requestFocus();});
        dialog.show();
    }
    /** 删除后卡片列表会重建，把焦点落到第一张卡片，别让遥控器再按一次都没反应。 */
    private void afterDelete(){
        render();
        content.post(()->{if(!isDestroyed()&&firstRecordAction!=null&&firstRecordAction.getParent()!=null)firstRecordAction.requestFocus();});
    }
    private String date(long time){if(time<=0)return "旧版记录 · 观看时间未知";java.util.Calendar today=java.util.Calendar.getInstance();today.set(java.util.Calendar.HOUR_OF_DAY,0);today.set(java.util.Calendar.MINUTE,0);today.set(java.util.Calendar.SECOND,0);today.set(java.util.Calendar.MILLISECOND,0);long start=today.getTimeInMillis();if(time>=start)return "今天";today.add(java.util.Calendar.DAY_OF_MONTH,-1);if(time>=today.getTimeInMillis())return "昨天";return new SimpleDateFormat("yyyy 年 M 月 d 日",Locale.CHINA).format(new Date(time));}
    private boolean isWithin(View view,ViewGroup parent){while(view!=null){if(view==parent)return true;android.view.ViewParent p=view.getParent();view=p instanceof View?(View)p:null;}return false;}
    private void hideKeyboard(){android.view.inputmethod.InputMethodManager im=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);if(im!=null)im.hideSoftInputFromWindow(search.getWindowToken(),0);search.clearFocus();}
    @Override protected void onResume(){super.onResume();if(library!=null){library.observe(refresh);render();library.sync(false);library.uploadPending();}}
    @Override protected void onPause(){if(library!=null)library.unobserve(refresh);super.onPause();}
    @Override protected void onDestroy(){ui.removeCallbacks(searched);if(library!=null)library.unobserve(refresh);super.onDestroy();}
    @Override protected void onSaveInstanceState(Bundle state){state.putInt("loaded",loaded);state.putString("query",query);super.onSaveInstanceState(state);}
    // ------------------------------------------------------------ 预约（只读同步）

    private void loadReservations(){
        if(!Account.load(this).loggedIn()){reserveLoading=false;reserveError="";render();return;}
        reserveLoading=true;reserveError="";render();
        final Account snapshot=Account.load(this);
        new Thread(()->{
            List<Reservations.Item> items=null;String failure="";
            try{items=Reservations.fetch(new AccountApi(this),snapshot);}
            catch(Exception error){failure=error.getMessage()==null?"预约列表暂时读不到":error.getMessage();}
            final List<Reservations.Item> result=items;final String message=failure;
            runOnUiThread(()->{
                if(isDestroyed())return;
                reserveLoading=false;
                if(result!=null){reserveItems.clear();reserveItems.addAll(result);}
                reserveError=message;
                render();
            });
        },"tv-reservations").start();
    }

    private void renderReservations(){
        content.removeAllViews();
        boolean loggedIn=Account.load(this).loggedIn();
        int offline=0,online=0;
        for(Reservations.Item item:reserveItems) if(item.online) online++; else offline++;
        summary.setText((loggedIn?"账号里的预约 · "+(offline+online)+" 部":"登录后同步账号里的预约")
                +(offline>0?" · 待上线 "+offline:"")+(online>0?" · 已上线 "+online:"")
                +"\n预约和取消都同步到账号；删除模式下点卡片右上角的 ✕ 取消预约");
        if(!reserveError.isEmpty()){
            LinearLayout empty=TvUi.column(this);empty.setPadding(dp(28),dp(40),dp(28),dp(36));
            empty.setBackground(TvFocus.round(this,18,TvUi.SURFACE,0,0));
            empty.addView(TvUi.heading(this,"预约列表暂时读不到",24));
            empty.addView(TvUi.text(this,reserveError,15,TvUi.DIM));
            TextView retry=TvUi.button(this,"重试",true,this::loadReservations);
            retry.setTag("reserve-retry");
            LinearLayout.LayoutParams retryLp=new LinearLayout.LayoutParams(dp(132),dp(44));
            retryLp.setMargins(0,dp(16),0,0);empty.addView(retry,retryLp);
            content.addView(empty);
            retry.requestFocus();
            return;
        }
        if(reserveLoading&&reserveItems.isEmpty()){
            content.addView(TvUi.text(this,"正在读取预约…",16,TvUi.DIM));
            return;
        }
        if(reserveItems.isEmpty()){
            LinearLayout empty=TvUi.column(this);empty.setPadding(dp(28),dp(40),dp(28),dp(36));
            empty.setBackground(TvFocus.round(this,18,TvUi.SURFACE,0,0));
            empty.addView(TvUi.heading(this,loggedIn?"这个账号还没有预约":"登录后可以看到预约",24));
            empty.addView(TvUi.text(this,loggedIn?"在电脑版里预约还没上线的短剧，这里会同步显示。":"手机和电视用同一个账号，预约列表是同一份。",15,TvUi.DIM));
            TextView action=TvUi.button(this,loggedIn?"去精选看看":"去登录",true,()->{
                if(loggedIn) finish(); else startActivity(new android.content.Intent(this,AccountActivity.class));
            });
            LinearLayout.LayoutParams actionLp=new LinearLayout.LayoutParams(dp(160),dp(44));
            actionLp.setMargins(0,dp(16),0,0);empty.addView(action,actionLp);
            content.addView(empty);
            action.requestFocus();
            return;
        }
        List<Reservations.Item> offlineItems=new ArrayList<>(),onlineItems=new ArrayList<>();
        for(Reservations.Item item:reserveItems) if(item.online) onlineItems.add(item); else offlineItems.add(item);
        List<List<View>> focus=new ArrayList<>();
        appendReserveSection("待上线",offlineItems,focus);
        appendReserveSection("已上线",onlineItems,focus);
        TvFocus.linkRows(focus);
        if(!focus.isEmpty()){
            firstRecordAction=focus.get(0).get(0);
            search.setNextFocusDownId(firstRecordAction.getId());
            content.post(()->{if(!isDestroyed()&&getCurrentFocus()==null)firstRecordAction.requestFocus();});
        }
    }

    private void appendReserveSection(String title,List<Reservations.Item> items,List<List<View>> focus){
        if(items.isEmpty())return;
        TextView heading=TvUi.heading(this,title+" · "+items.size()+" 部",20);
        heading.setPadding(0,dp(16),0,dp(12));
        content.addView(heading);
        for(int from=0;from<items.size();from+=5){
            LinearLayout row=TvUi.row(this);row.setGravity(android.view.Gravity.TOP);List<View> cells=new ArrayList<>();
            for(int i=0;i<5;i++){
                if(from+i>=items.size()){break;}
                View card=reserveCard(items.get(from+i));
                LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(dp(138),-2);
                p.setMargins(0,0,dp(14),dp(14));
                row.addView(card,p);cells.add(card);
            }
            content.addView(row);focus.add(cells);
        }
    }

    private View reserveCard(Reservations.Item item){
        LinearLayout card=TvUi.column(this);
        card.setId(View.generateViewId());
        card.setTag("reserve:"+item.id);
        card.setPadding(dp(6),dp(6),dp(6),dp(8));
        TvFocus.applyCard(card,this,12);
        FrameLayout posterBox=new FrameLayout(this);
        posterBox.addView(TvUi.poster(this,item.cover,126,134));
        if(deleteMode&&!item.id.isEmpty())posterBox.addView(deleteBadge("remove:"+item.id,item.title),deleteLp());
        card.addView(posterBox,new LinearLayout.LayoutParams(dp(126),dp(134)));
        TextView title=TvUi.heading(this,item.title.isEmpty()?"预约作品":item.title,14);
        title.setMaxLines(3);title.setMinLines(3);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setPadding(dp(4),dp(8),dp(4),0);
        card.addView(title,new LinearLayout.LayoutParams(-1,-2));
        TextView meta=TvUi.text(this,reserveMeta(item),11,item.online?TvUi.ACCENT:TvUi.DIM);
        meta.setSingleLine();
        meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        meta.setPadding(dp(2),dp(4),dp(2),0);
        card.addView(meta,new LinearLayout.LayoutParams(dp(126),-2));
        card.setContentDescription(item.title+"，"+reserveMeta(item));
        card.setOnClickListener(v->{
            if(deleteMode){
                if(item.id.isEmpty())return;
                confirmDelete("预约",item.title.isEmpty()?"预约作品":item.title,()->cancelReservation(item));
                return;
            }
            if(item.online&&!item.id.isEmpty()){
                Api.Series series=new Api.Series();
                series.seriesId=item.id;
                series.title=item.title;
                series.cover=item.cover;
                series.episodeCount=item.episodeCount;
                SeriesDialog.show(this,series,library);
            }else{
                new android.app.AlertDialog.Builder(this).setTitle(item.title)
                        .setMessage(reserveMeta(item)+"\n\n还没上线，上线后可以在播放页选集观看。")
                        .setPositiveButton("知道了",null).show();
            }
        });
        return card;
    }

    private String reserveMeta(Reservations.Item item){
        if(!item.note.isEmpty())return item.note;
        if(item.publishAt>0)
            return "预计 "+new SimpleDateFormat("M月d日",Locale.CHINA).format(new Date(item.publishAt))+" 上线";
        return item.online?"已上线":"待上线";
    }

    /** 取消预约要走账号接口；成功后从当前列表移除，失败把原因显示出来。 */
    private void cancelReservation(Reservations.Item item){
        final Account snapshot=Account.load(this);
        new Thread(()->{
            String failure="";
            try{ new AccountApi(this).setReservation(snapshot,item.id,false); }
            catch(Exception error){failure=error.getMessage()==null?"取消预约失败":error.getMessage();}
            final String message=failure;
            runOnUiThread(()->{
                if(isDestroyed())return;
                if(!message.isEmpty()){
                    android.widget.Toast.makeText(this,"取消预约失败："+message,android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                reserveItems.remove(item);
                afterDelete();
            });
        },"tv-reserve-cancel").start();
    }

    private int dp(int value){return TvUi.dp(this,value);}
}
