package cn.hongguo.tv.sign;

import android.content.Context;
import android.net.Uri;
import android.os.Process;
import org.json.JSONArray;
import java.io.File;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.InflaterInputStream;
import com.bytedance.mobsec.metasec.ml.MS;
import cn.hongguo.tv.account.DeviceIdentity;

/** Domestic SDK JNI adapter. Signs the actual request bytes; no native offsets or emulator. */
public final class RequestSigner {
    private static Context application;
    private static boolean loaded;
    private static long manager;
    private static boolean initialized;
    private static boolean failed;
    private final Context context;
    private static String lastFailure = "";
    private static final String HEADER_PATTERN="X-(Argus|Gorgon|Helios|Khronos|Ladon|Medusa)";

    public RequestSigner(Context context){this.context=context.getApplicationContext();}
    public static synchronized void bind(Context context){application=context.getApplicationContext();}
    public static synchronized boolean isReady(){return loaded && hasUsableManager(initialized,manager,MS.sHttpManager);}
    public static synchronized String failureReason(){return failed?lastFailure:"";}
    static boolean hasUsableManager(boolean sdkInitialized,long fallbackManager,long httpManager) {
        return sdkInitialized && (fallbackManager!=0L || httpManager!=0L);
    }

    /** Fixed diagnostic codes and messages only; request bytes and native exception text never escape. */
    public static final class SigningException extends IOException {
        private final String code;
        public SigningException(String code) {
            super(messageFor(code));
            this.code = recognized(code) ? code : "SIGN";
        }
        public String getCode() { return code; }
        private static boolean recognized(String code) {
            return "ABI_MISMATCH".equals(code) || "INTEGRITY".equals(code) || "LOAD".equals(code)
                    || "CONFIG".equals(code) || "INITIALIZE".equals(code) || "SIGN".equals(code)
                    || "CONTEXT".equals(code) || "REQUEST".equals(code);
        }
        private static String messageFor(String code) {
            if ("ABI_MISMATCH".equals(code)) return "播放组件位数与当前进程不匹配";
            if ("INTEGRITY".equals(code)) return "播放组件校验失败，请更新应用";
            if ("LOAD".equals(code)) return "播放组件加载失败";
            if ("CONFIG".equals(code)) return "播放组件配置异常";
            if ("INITIALIZE".equals(code)) return "播放组件初始化失败";
            if ("CONTEXT".equals(code)) return "播放组件尚未就绪";
            if ("REQUEST".equals(code)) return "请求头格式不正确";
            return "内容验证暂不可用";
        }
    }

    public Map<String,String> sign(String url,Map<String,String> headers)throws IOException{
        return sign(url,headers,null);
    }
    public Map<String,String> sign(String url,Map<String,String> headers,byte[] body)throws IOException{
        synchronized(RequestSigner.class){
            try{
                initialize(url);
                long httpManager=MS.sHttpManager;
                Object result;
                if(httpManager!=0L){
                    // Header-ABI security call: the SDK receives the request URL
                    // plus every header that participates in the signature as a
                    // flat name/value String[] (the SDK adds its own X-* values).
                    String[][] built=headerPairs(headers);
                    result=ms.bd.c.m.a(50331649,0,httpManager,url,built[1]);
                }else{
                    // Fallback for SDK builds without the manager callback.
                    result=ms.bd.c.m.a(33554438,0,manager,url,body);
                }
                if(!(result instanceof String[]))throw new SigningException("SIGN");
                String[] pairs=(String[])result;
                Map<String,String> output=new LinkedHashMap<>();
                for(int i=0;i+1<pairs.length;i+=2){
                    String name=pairs[i],value=pairs[i+1];
                    if(name!=null && name.matches(HEADER_PATTERN) && value!=null && !value.isEmpty()
                        && value.indexOf('\r')<0 && value.indexOf('\n')<0)output.put(name,value);
                }
                if(!output.containsKey("X-Argus")||!output.containsKey("X-Gorgon")||!output.containsKey("X-Khronos"))
                    throw new SigningException("SIGN");
                failed=false;lastFailure="";
                return output;
            }catch(SigningException error){failed=true;lastFailure=error.getMessage();throw error;}
            catch(Throwable error){failed=true;lastFailure="内容验证暂不可用";throw new SigningException("SIGN");}
        }
    }

    private static final java.util.Set<String> SDK_HEADERS=new java.util.HashSet<>(java.util.Arrays.asList(
            "x-argus","x-gorgon","x-helios","x-khronos","x-ladon","x-medusa"));

    /** Flat name/value header list for the header-ABI call; SDK headers are excluded. */
    private static String[][] headerPairs(Map<String,String> source)throws IOException{
        java.util.LinkedHashMap<String,String> clean=new java.util.LinkedHashMap<>();
        for(Map.Entry<String,String> entry:source.entrySet()){
            String name=entry.getKey(),value=entry.getValue();
            if(name==null||value==null)continue;
            if(name.isEmpty())throw new SigningException("REQUEST");
            for(int ci=0;ci<name.length();ci++){char cc=name.charAt(ci);if(cc<0x21||cc>0x7e)throw new SigningException("REQUEST");}
            if(value.indexOf('\r')>=0||value.indexOf('\n')>=0)throw new SigningException("REQUEST");
            String canonical=name.toLowerCase(java.util.Locale.ROOT);
            if(SDK_HEADERS.contains(canonical))continue;
            clean.put(name,value);
        }
        String[] pairs=new String[clean.size()*2];
        int at=0;
        for(Map.Entry<String,String> entry:clean.entrySet()){
            pairs[at++]=entry.getKey();pairs[at++]=entry.getValue();
        }
        return new String[][]{{"count",String.valueOf(clean.size())},pairs};
    }

    private void initialize(String url)throws Exception{
        Context ctx=application!=null?application:context;
        if(ctx==null)throw new SigningException("CONTEXT");
        Uri uri=Uri.parse(url);
        String version=uri.getQueryParameter("version_name");
        String code=uri.getQueryParameter("version_code");
        MS.sVersion=version==null?"7.4.3.32":version;
        try{MS.sVersionCode=code==null?74332:Integer.parseInt(code);}catch(NumberFormatException error){MS.sVersionCode=74332;}
        if(!loaded){
            File library=new File(ctx.getApplicationInfo().nativeLibraryDir,"libhongguo_signer.so");
            // Device capabilities can list both ARM ABIs. Only the current process
            // determines which extracted library and integrity hash Android selected.
            boolean process64Bit=cn.hongguo.tv.util.Abi.process64Bit();
            NativeSignerLibrary.verify(library,process64Bit);
            MS.sFilesDir=ctx.getFilesDir().getAbsolutePath();
            MS.sContext=ctx;
            // 32 位签名 so 依赖系统 libstdc++；libc++_shared 只在 64 位包内。
            try {
                if(process64Bit)System.loadLibrary("c++_shared");
                System.load(library.getAbsolutePath());
            } catch (Throwable failure) {
                throw new SigningException("LOAD");
            }
            loaded=true;
        }
        if(hasUsableManager(initialized,manager,MS.sHttpManager))return;
        initialized=false;manager=0L;
        byte[] metadata;
        try(InputStream stream=new InflaterInputStream(ctx.getAssets().open("sdk-metadata.bin"))){
            ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] block=new byte[2048];int count;
            while((count=stream.read(block))>0){if(output.size()+count>16384)throw new SigningException("CONFIG");output.write(block,0,count);}
            metadata=output.toByteArray();
        } catch (Exception failure) {
            throw new SigningException("CONFIG");
        }
        try {
            JSONArray config=new JSONArray(new String(metadata,"UTF-8"));
            String[] device=DeviceIdentity.load(ctx);
            config.put(6,device[0]);config.put(8,device[1]);config.put(13,device[0]);
            // A failed previous initialization must not lend a stale callback
            // handle to this attempt. The SDK reports the new handle during init.
            MS.sHttpManager=0L;
            ms.bd.c.m.a(16777219,0,0L,null,ctx);
            if(!Boolean.TRUE.equals(ms.bd.c.m.a(67108865,0,0L,config.toString(),null)))
                throw new SigningException("INITIALIZE");
            Object id=ms.bd.c.m.a(67108866,0,0L,null,null);
            long fallbackManager=id instanceof Long?((Long)id).longValue():0L;
            // ARM32 SDKs provide the HTTP manager callback but return null for
            // this optional fallback-manager operation. The signing path above
            // already uses that callback; requiring both handles rejects a ready SDK.
            if(!hasUsableManager(true,fallbackManager,MS.sHttpManager))throw new SigningException("INITIALIZE");
            manager=fallbackManager;initialized=true;failed=false;lastFailure="";
        } catch (Throwable failure) {
            throw new SigningException("INITIALIZE");
        }
    }
}
