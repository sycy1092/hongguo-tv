package cn.hongguo.tv.ui;

import android.content.Intent;
import android.graphics.Rect;
import android.test.InstrumentationTestCase;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.List;
import cn.hongguo.tv.account.Account;

/** Real remote events on an empty QA user; never deletes or replaces an existing account. */
public class AccountRemoteDeviceTest extends InstrumentationTestCase {
    private AccountActivity activity;

    @Override protected void setUp() throws Exception {
        super.setUp();
        assertTrue(getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse("Use an empty QA user; existing accounts must remain untouched",
                Account.load(getInstrumentation().getTargetContext()).loggedIn());
        activity=(AccountActivity)getInstrumentation().startActivitySync(new Intent(
                getInstrumentation().getTargetContext(),AccountActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        getInstrumentation().waitForIdleSync();
    }
    @Override protected void tearDown() throws Exception {
        if(activity!=null)getInstrumentation().runOnMainSync(()->activity.finish());
        super.tearDown();
    }
    private Object field(String name)throws Exception {
        Field f=AccountActivity.class.getDeclaredField(name);f.setAccessible(true);return f.get(activity);
    }
    private void focus(View view)throws Exception {
        getInstrumentation().runOnMainSync(()->{view.setFocusableInTouchMode(true);assertTrue(view.requestFocus());});
        getInstrumentation().waitForIdleSync();Thread.sleep(200);
    }
    private void key(int code) {
        getInstrumentation().sendKeyDownUpSync(code);getInstrumentation().waitForIdleSync();
    }
    private Rect bounds(View view) {
        int[] p=new int[2];view.getLocationOnScreen(p);return new Rect(p[0],p[1],p[0]+view.getWidth(),p[1]+view.getHeight());
    }
    private void assertFullyVisible(View view, String message) {
        Rect visible=new Rect();assertTrue(message,view.getGlobalVisibleRect(visible));
        int[] origin=new int[2];activity.getWindow().getDecorView().getLocationOnScreen(origin);
        visible.offset(origin[0],origin[1]);assertEquals(message,bounds(view),visible);
    }
    public void testCodeDownReachesLoginAndUpReturnsToCode()throws Exception {
        View code=(View)field("codeInput"),login=(View)field("loginBtn");
        focus(code);key(KeyEvent.KEYCODE_DPAD_DOWN);
        assertSame("Down from the verification field must reach the login action below it",login,activity.getCurrentFocus());
        key(KeyEvent.KEYCODE_DPAD_UP);assertSame(code,activity.getCurrentFocus());
    }
    @SuppressWarnings("unchecked")
    public void testPhoneAndCodeRemainVisibleBesideKeypad()throws Exception {
        View phone=(View)field("mobileInput"),code=(View)field("codeInput"),host=(View)field("keypadHost");
        focus(code);
        saveEmptyLayout();
        Rect p=bounds(phone),c=bounds(code),k=bounds(host);
        assertTrue("The keypad belongs to the right of the form, without covering it",k.left>=c.right);
        assertTrue(p.top< c.top);assertTrue(host.isShown());
        assertFullyVisible(host,"The complete keypad panel must fit beside the form");
        assertFullyVisible(code,"The code field must remain visible");
        for (TextView key : (List<TextView>)field("keypadKeys")) {
            assertFullyVisible(key,"No numeric key may be clipped: "+key.getText());
        }
        View login=(View)field("loginBtn");
        assertFullyVisible(login,"The login action must remain visible");
        assertFullyVisible((View)field("importAccountBtn"),"The optional import action must remain accessible on the same screen");
    }
    private void saveEmptyLayout() {
        getInstrumentation().runOnMainSync(()->{
            View decor=activity.getWindow().getDecorView();
            android.graphics.Bitmap bitmap=android.graphics.Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
            decor.draw(new android.graphics.Canvas(bitmap));
            try(java.io.FileOutputStream output=new java.io.FileOutputStream(
                    new java.io.File(activity.getFilesDir(),"account-remote-layout.png"))) {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,output);
            }catch(java.io.IOException error){throw new AssertionError(error);}finally{bitmap.recycle();}
        });
    }
    @SuppressWarnings("unchecked")
    public void testRemoteNumberGridEditsSelectedFieldAndBackClosesIt()throws Exception {
        EditText code=(EditText)field("codeInput");
        focus(code);key(KeyEvent.KEYCODE_DPAD_RIGHT);
        assertEquals(1,((Integer)field("keypadTarget")).intValue());
        List<TextView> keys=(List<TextView>)field("keypadKeys");
        assertTrue("Right from the code field must enter the adjacent number grid",keys.contains(activity.getCurrentFocus()));
        assertEquals("7",((TextView)activity.getCurrentFocus()).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_LEFT);assertSame(code,activity.getCurrentFocus());
        focus(keys.get(0));
        key(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals("4",((TextView)activity.getCurrentFocus()).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals("5",((TextView)activity.getCurrentFocus()).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_CENTER);assertEquals("5",code.getText().toString());
        assertEquals("",((EditText)field("mobileInput")).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals("8",((TextView)activity.getCurrentFocus()).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_DOWN);assertEquals("0",((TextView)activity.getCurrentFocus()).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_RIGHT);assertEquals("删除",((TextView)activity.getCurrentFocus()).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_CENTER);assertEquals("",code.getText().toString());
        key(KeyEvent.KEYCODE_BACK);
        assertEquals(View.GONE,((View)field("keypadHost")).getVisibility());
        assertFalse(activity.isFinishing());assertSame(field("loginBtn"),activity.getCurrentFocus());
    }
    public void testFormUsesVerticalStepsAndHardwareNumbersStillWork()throws Exception {
        View phone=(View)field("mobileInput");focus(phone);
        key(KeyEvent.KEYCODE_1);assertEquals("1",((EditText)phone).getText().toString());
        key(KeyEvent.KEYCODE_DPAD_DOWN);assertSame(field("sendCodeBtn"),activity.getCurrentFocus());
        key(KeyEvent.KEYCODE_DPAD_DOWN);assertSame(field("codeInput"),activity.getCurrentFocus());
        key(KeyEvent.KEYCODE_DPAD_DOWN);assertSame(field("loginBtn"),activity.getCurrentFocus());
    }
    @SuppressWarnings("unchecked")
    public void testCompleteInputReturnsToNextStepWithoutSendingRequests()throws Exception {
        List<TextView> keys=(List<TextView>)field("keypadKeys");
        TextView done=keys.get(keys.size()-1);
        focus((View)field("mobileInput"));focus(done);key(KeyEvent.KEYCODE_DPAD_CENTER);
        assertSame(field("sendCodeBtn"),activity.getCurrentFocus());
        assertEquals(View.GONE,((View)field("keypadHost")).getVisibility());
        focus((View)field("codeInput"));focus(done);key(KeyEvent.KEYCODE_DPAD_CENTER);
        assertSame(field("loginBtn"),activity.getCurrentFocus());
        assertEquals(View.GONE,((View)field("keypadHost")).getVisibility());
        assertFalse((Boolean)field("smsBusy"));
        assertEquals("",((TextView)field("statusView")).getText().toString());
    }
    public void testHardwareDigitsAndDeleteAfterOpeningRemoteKeypad()throws Exception {
        EditText phone=(EditText)field("mobileInput");focus(phone);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        assertNotSame(phone,activity.getCurrentFocus());
        key(KeyEvent.KEYCODE_1);assertEquals("1",phone.getText().toString());
        key(KeyEvent.KEYCODE_NUMPAD_2);assertEquals("12",phone.getText().toString());
        key(KeyEvent.KEYCODE_DEL);assertEquals("1",phone.getText().toString());
        assertEquals("",((EditText)field("codeInput")).getText().toString());
    }
}
