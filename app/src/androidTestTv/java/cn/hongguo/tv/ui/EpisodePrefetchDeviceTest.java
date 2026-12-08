package cn.hongguo.tv.ui;

import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.test.InstrumentationTestCase;
import android.view.PixelCopy;
import android.view.SurfaceView;
import java.io.*;
import java.net.*;
import java.net.Proxy;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import org.json.*;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.cache.MediaCache;
import cn.hongguo.tv.cache.HistoryStore;
import cn.hongguo.tv.cache.WatchRecord;
import cn.hongguo.tv.media.PreparationCancellation;

/** Actual decoder + local slow HTTP download through the production file-preparation path. */
public class EpisodePrefetchDeviceTest extends InstrumentationTestCase {
    private PrefetchPlayerFixtureActivity activity;
    private ServerSocket server;
    private byte[] media;
    private volatile boolean stopped;
    private volatile String blocked = "";
    private CountDownLatch gate = new CountDownLatch(1), entered = new CountDownLatch(1);
    private final Map<String,AtomicInteger> downloads = new ConcurrentHashMap<>();
    private String prefix;
    private ProxySelector previousProxy;

    @Override protected void setUp() throws Exception {
        super.setUp();
        assertTrue(getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse("Existing accounts are never cleared", Account.load(getInstrumentation().getTargetContext()).loggedIn());
        previousProxy=ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector(){
            @Override public List<Proxy> select(URI uri){return "127.0.0.1".equals(uri.getHost())||previousProxy==null?Collections.singletonList(Proxy.NO_PROXY):previousProxy.select(uri);}
            @Override public void connectFailed(URI uri,SocketAddress address,IOException error){if(previousProxy!=null)previousProxy.connectFailed(uri,address,error);}
        });
        prefix = "qa-prefetch-" + (getName().hashCode() & 0x7fffffff) + "-";
        MediaCache cache = new MediaCache(getInstrumentation().getTargetContext());
        for (int i=1;i<=5;i++) for (int cap:new int[]{1080,720,480}) {
            File file=cache.plainFile(prefix+i,cap+"p"); if(file.exists())assertTrue(file.delete());
        }
        try(InputStream in=getInstrumentation().getContext().getAssets().open("prefetch-fixture.mp4")) {
            ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] block=new byte[8192]; int count;
            while((count=in.read(block))!=-1)out.write(block,0,count); media=out.toByteArray();
        }
        server=new ServerSocket(0,4,InetAddress.getByName("127.0.0.1"));
        new Thread(()->{while(!stopped){try{Socket socket=server.accept();new Thread(()->serve(socket),"prefetch-http").start();}catch(IOException error){break;}}},"prefetch-server").start();
    }
    private void serve(Socket socket) {
        try(Socket connection=socket) {
            BufferedReader input=new BufferedReader(new InputStreamReader(connection.getInputStream(),"US-ASCII"));
            String request=input.readLine();if(request==null)return;String path=request.split(" ")[1];
            String line;while((line=input.readLine())!=null&&!line.isEmpty()){}
            downloads.computeIfAbsent(path,key->new AtomicInteger()).incrementAndGet();
            OutputStream out=connection.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: "+media.length+"\r\nConnection: close\r\n\r\n").getBytes("US-ASCII"));
            int half=media.length/2;out.write(media,0,half);out.flush();
            if(path.contains(blocked)&&!blocked.isEmpty()){entered.countDown();gate.await(15,TimeUnit.SECONDS);}
            out.write(media,half,media.length-half);out.flush();
        } catch(Exception ignored) { }
    }
    @Override protected void tearDown() throws Exception {
        stopped=true;gate.countDown();if(server!=null)server.close();
        if(activity!=null){main(()->{activity.finish();return null;});await(()->activity.isDestroyed(),5000);}
        ProxySelector.setDefault(previousProxy);
        super.tearDown();
    }
    private <T>T main(Supplier<T> action) {
        AtomicReference<T> value=new AtomicReference<>();AtomicReference<Throwable> error=new AtomicReference<>();
        getInstrumentation().runOnMainSync(()->{try{value.set(action.get());}catch(Throwable e){error.set(e);}});
        if(error.get()!=null)throw new AssertionError(error.get());return value.get();
    }
    private Object field(String name){return field(activity,name,PlayerActivity.class);}
    private Object field(Object target,String name,Class<?> type){try{Field f=type.getDeclaredField(name);f.setAccessible(true);return f.get(target);}catch(Exception e){throw new AssertionError(e);}}
    private Object job(String name){Object j=field("nextEpisodeLoad");return j==null?null:field(j,name,j.getClass());}
    private void set(String name,Object value){try{Field f=PlayerActivity.class.getDeclaredField(name);f.setAccessible(true);f.set(activity,value);}catch(Exception e){throw new AssertionError(e);}}
    private void invoke(String name,Class<?>[] types,Object... values){try{Method m=PlayerActivity.class.getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(activity,values);}catch(Exception e){throw new AssertionError(e);}}
    private void await(Supplier<Boolean> condition,long timeout)throws Exception {
        long end=android.os.SystemClock.uptimeMillis()+timeout;
        while(android.os.SystemClock.uptimeMillis()<end){if(main(condition))return;Thread.sleep(20);}
        assertTrue("Timed out waiting for player state: "+main(()->{
            MediaPlayer mp=(MediaPlayer)field("player");
            return "index="+field("index")+",prepared="+field("prepared")+",wanted="+field("playbackWanted")
                    +",userPaused="+field("userPaused")+",status="+field("playbackStatusProbe")
                    +",position="+(mp==null?-1:mp.getCurrentPosition())+",duration="+(mp==null?-1:mp.getDuration());
        }),main(condition));
    }
    private int count(int episode,int cap){AtomicInteger count=downloads.get("/"+prefix+episode+"/"+cap+".mp4");return count==null?0:count.get();}
    private void open()throws Exception {
        JSONArray eps=new JSONArray();for(int i=1;i<=5;i++)eps.put(new JSONObject().put("vid",prefix+i).put("num",i));
        getInstrumentation().getTargetContext().getSharedPreferences("cn.hongguo.tv.ui.PrefetchPlayerFixtureActivity",0).edit()
                .putInt("quality",0).putInt("speed",0).putBoolean("autoplay",true).apply();
        Intent intent=new Intent(getInstrumentation().getTargetContext(),PrefetchPlayerFixtureActivity.class)
                .putExtra(PlayerActivity.EXTRA_SERIES_ID,"9900000000000000004").putExtra(PlayerActivity.EXTRA_TITLE,"预加载验收")
                .putExtra(PlayerActivity.EXTRA_EPISODES,eps.toString()).putExtra(PlayerActivity.EXTRA_START_INDEX,0)
                .putExtra("start_position_ms",0L).putExtra("fixture_origin","http://127.0.0.1:"+server.getLocalPort())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        activity=(PrefetchPlayerFixtureActivity)getInstrumentation().startActivitySync(intent);
        await(()->(Boolean)field("prepared")&&((MediaPlayer)field("player")).getCurrentPosition()>250,10000);
    }
    private void choose(int i){main(()->{set("requestedStartPosition",0L);invoke("play",new Class<?>[]{int.class},i);return null;});}
    private Bitmap frame()throws Exception {
        Bitmap bitmap=Bitmap.createBitmap(160,90,Bitmap.Config.ARGB_8888);CountDownLatch done=new CountDownLatch(1);AtomicInteger result=new AtomicInteger(-1);
        main(()->{PixelCopy.request((SurfaceView)field("surface"),bitmap,value->{result.set(value);done.countDown();},new Handler(Looper.getMainLooper()));return null;});
        assertTrue(done.await(3,TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,result.get());return bitmap;
    }
    public void testNextFileIsReadyBeforeSelectionAndReusedWithoutDownload()throws Exception {
        open();await(()->job("file")!=null,8000);assertEquals(1,count(2,1080));
        long started=android.os.SystemClock.uptimeMillis();choose(1);
        await(()->(Integer)field("index")==1&&(Boolean)field("prepared")&&((MediaPlayer)field("player")).getCurrentPosition()>100,3000);
        assertEquals("A preloaded episode must not be downloaded again",1,count(2,1080));
        assertTrue("Cached handoff took too long",android.os.SystemClock.uptimeMillis()-started<2000);
    }
    public void testPendingDownloadIsAdoptedAndOldPixelsStayVisibleWithoutProgressMisattribution()throws Exception {
        blocked=prefix+"2";open();assertTrue(entered.await(5,TimeUnit.SECONDS));
        Object warm=main(()->field("nextEpisodeLoad"));MediaPlayer old=main(()->(MediaPlayer)field("player"));choose(1);Thread.sleep(150);
        Bitmap held=frame();Thread.sleep(350);Bitmap later=frame();
        try{assertTrue("The previous frame must remain stable during download",held.sameAs(later));int colored=0;for(int y=0;y<90;y+=4)for(int x=0;x<160;x+=4)if((held.getPixel(x,y)&0xffffff)>0x202020)colored++;assertTrue("Held surface is black",colored>50);}finally{held.recycle();later.recycle();}
        assertSame(warm,main(()->field("activeEpisodeLoad")));assertSame(old,main(()->field("player")));assertEquals(1,count(2,1080));
        main(()->{invoke("flushProgress",new Class<?>[0]);invoke("togglePause",new Class<?>[0]);return null;});
        WatchRecord record=HistoryStore.get(activity).find((String)main(()->field("playbackOwner")),"9900000000000000004");assertEquals(1,record.episode);
        gate.countDown();await(()->(Boolean)field("prepared")&&(Integer)field("index")==1,5000);
        assertFalse("Pause during loading must survive handoff",main(()->((MediaPlayer)field("player")).isPlaying()));assertEquals(1,count(2,1080));
    }
    public void testAnotherSelectionCancelsOldPreloadAndIgnoresItsLateResult()throws Exception {
        blocked=prefix+"2";open();assertTrue(entered.await(5,TimeUnit.SECONDS));
        PreparationCancellation cancellation=(PreparationCancellation)main(()->job("cancellation"));choose(3);
        await(()->(Boolean)field("prepared")&&(Integer)field("index")==3,5000);assertTrue(cancellation.cancelled());
        gate.countDown();Thread.sleep(250);assertEquals(3,main(()->field("index")));assertEquals(1,count(4,1080));
    }
    public void testQualityChangeDropsWrongQualityPreloadAndBuildsANewOne()throws Exception {
        blocked=prefix+"2";open();assertTrue(entered.await(5,TimeUnit.SECONDS));
        PreparationCancellation cancellation=(PreparationCancellation)main(()->job("cancellation"));
        main(()->{invoke("cycleQuality",new Class<?>[0]);return null;});gate.countDown();
        await(()->(Boolean)field("prepared")&&job("file")!=null&&(Integer)job("cap")==720,6000);
        assertTrue(cancellation.cancelled());assertEquals(1,count(2,720));
    }
    public void testNaturalCompletionUsesReadyNextFile()throws Exception {
        open();await(()->job("file")!=null,8000);
        main(()->{set("autoplay",true);return null;});
        // Let actual decoded samples finish; a default sync-frame seek could
        // land at the previous keyframe rather than the requested timestamp.
        await(()->(Integer)field("index")==1&&(Boolean)field("prepared")&&((MediaPlayer)field("player")).getCurrentPosition()>100,16000);
        assertEquals(1,count(2,1080));
        WatchRecord record=HistoryStore.get(activity).find((String)main(()->field("playbackOwner")),"9900000000000000004");
        assertEquals(1,record.episode);assertEquals(12000L,record.position);
    }
    public void testNaturalCompletionWithAutoplayOffPreservesEndProgress()throws Exception {
        open();await(()->job("file")!=null,8000);
        main(()->{invoke("toggleAutoplay",new Class<?>[0]);return null;});
        await(()->"本集播放完毕".equals(field("playbackStatusProbe")),16000);
        assertEquals(0,main(()->field("index")));
        main(()->{invoke("flushProgress",new Class<?>[0]);return null;});
        WatchRecord record=HistoryStore.get(activity).find((String)main(()->field("playbackOwner")),"9900000000000000004");
        assertEquals(12000L,record.position);
    }
    public void testLeavingPlayerCancelsBackgroundDownload()throws Exception {
        blocked=prefix+"2";open();assertTrue(entered.await(5,TimeUnit.SECONDS));
        PreparationCancellation cancellation=(PreparationCancellation)main(()->job("cancellation"));
        main(()->{activity.finish();return null;});await(()->activity.isDestroyed(),4000);assertTrue(cancellation.cancelled());
    }
}
