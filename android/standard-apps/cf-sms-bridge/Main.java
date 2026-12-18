package dev.capabilityfabric.sms;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Telephony;
import android.security.keystore.*;
import android.telephony.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.io.*;
import java.net.*;
import java.security.*;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

public class Main extends Activity {
 static final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
 static final String READ="android.permission.READ_SMS", RECEIVE="android.permission.RECEIVE_SMS", SEND="android.permission.SEND_SMS", PHONE="android.permission.READ_PHONE_STATE";
 static SharedPreferences prefs(Context c){return c.getSharedPreferences("bridge",0);}
 static boolean ok(Context c,String perm){return c.checkSelfPermission(perm)==PackageManager.PERMISSION_GRANTED;}
 static String seal(String s,boolean encrypt)throws Exception{
  KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
  if(!store.containsAlias("bridge")){
   KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
   gen.init(new KeyGenParameterSpec.Builder("bridge",3).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());gen.generateKey();
  }
  Key k=store.getKey("bridge",null); Cipher ci=Cipher.getInstance("AES/GCM/NoPadding");
  if(encrypt){ci.init(Cipher.ENCRYPT_MODE,k);return Base64.getEncoder().encodeToString(ci.getIV())+"."+Base64.getEncoder().encodeToString(ci.doFinal(s.getBytes(StandardCharsets.UTF_8)));}
  String[] v=s.split("\\.");ci.init(Cipher.DECRYPT_MODE,k,new GCMParameterSpec(128,Base64.getDecoder().decode(v[0])));
  return new String(ci.doFinal(Base64.getDecoder().decode(v[1])),StandardCharsets.UTF_8);
 }
 static JSONObject call(String base,String op,String key,JSONObject obj)throws Exception{
  HttpsURLConnection h=(HttpsURLConnection)new URL(base+"/"+op).openConnection();
  try{
   h.setInstanceFollowRedirects(false);h.setConnectTimeout(12000);h.setReadTimeout(18000);
   h.setRequestMethod("POST");h.setDoOutput(true);h.setRequestProperty("Content-Type","application/json");
   h.setRequestProperty("Authorization","Bearer "+key);
   try(OutputStream o=h.getOutputStream()){o.write(obj.toString().getBytes(StandardCharsets.UTF_8));}
   int code=h.getResponseCode();
   if(code!=200)throw new IOException("HTTP "+code);
   try(BufferedReader br=new BufferedReader(new InputStreamReader(h.getInputStream(),StandardCharsets.UTF_8))){
    String line=br.readLine();if(line==null||line.length()>24000)throw new IOException();return new JSONObject(line);
   }
  }finally{h.disconnect();}
 }
 static JSONObject api(Context c,String op,JSONObject b)throws Exception{
  SharedPreferences p=prefs(c);
  if(!p.contains("key"))throw new IOException();
  return call(p.getString("base",""),op,seal(p.getString("key",""),false),b);
 }
 static void schedule(Context c,boolean periodic){
  JobInfo.Builder b=new JobInfo.Builder(periodic?201:202,new ComponentName(c,SyncJob.class)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
  if(periodic)b.setPeriodic(900000L).setPersisted(true);
  c.getSystemService(JobScheduler.class).schedule(b.build());
 }
 static void reports(Context c)throws Exception{
  SharedPreferences p=prefs(c);
  for(Map.Entry<String,?> entry:p.getAll().entrySet())if(entry.getKey().startsWith("event.")){
   String k=entry.getKey();
   api(c,"report",new JSONObject((String)entry.getValue()));
   p.edit().remove(k).commit();
  }
 }
 static int sync(Context c)throws Exception{
  SharedPreferences p=prefs(c);if(!p.contains("key"))return 0;
  reports(c);
  Set<String> selected=p.getStringSet("numbers",Collections.emptySet());
  boolean can=p.getBoolean("on",false)&&ok(c,READ)&&!selected.isEmpty();
  int n=0, pages=0;boolean complete=true;
  if(can){
   long last=p.getLong("cursor",0),cursor=last;
   String[] cols={"_id","address","date","body","type","read"};
   try(Cursor r=c.getContentResolver().query(Telephony.Sms.CONTENT_URI,cols,"(_id>? OR date>?) AND type IN (1,2)",new String[]{""+last,""+(p.getBoolean("more",false)?Long.MAX_VALUE:System.currentTimeMillis()-86400000L)},"_id ASC")){
    if(r==null)throw new IOException();
    JSONArray batch=new JSONArray();
    while(r.moveToNext()){
     if(!p.getBoolean("on",false))return n;
     cursor=Math.max(cursor,r.getLong(0));String from=Policy.phone(r.getString(1));
     if(!selected.contains(from)||!Policy.safe(r.getString(3)))continue;
     batch.put(new JSONObject().put("id",r.getLong(0)).put("address",from).put("time",r.getLong(2)).put("text",r.getString(3)).put("type",r.getInt(4)).put("read",r.getInt(5)));
     if(batch.length()==30){
      api(c,"sync",new JSONObject().put("messages",batch));n+=batch.length();batch=new JSONArray();
      p.edit().putLong("cursor",cursor).commit();
      if(++pages>=20){complete=false;break;}
     }
    }
    if(batch.length()>0){api(c,"sync",new JSONObject().put("messages",batch));n+=batch.length();}
    p.edit().putLong("cursor",cursor).putBoolean("more",!complete).commit();
   }
   if(!complete)schedule(c,false);
  }
  JSONObject reply=api(c,"poll",new JSONObject().put("sync",can).put("complete",can&&complete).put("send",ok(c,SEND)&&ok(c,PHONE)));
  p.edit().putLong("seen",System.currentTimeMillis()).putBoolean("pending",reply.has("command")).commit();
  return n;
 }
 public static class Incoming extends BroadcastReceiver{
  public void onReceive(Context c,Intent i){if(Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(i.getAction())&&prefs(c).getBoolean("on",false))schedule(c,false);}
 }
 public static class SyncJob extends JobService{
  public boolean onStartJob(JobParameters j){
   worker.execute(()->{boolean retry=false;try{sync(this);}catch(Exception e){retry=true;}jobFinished(j,retry);});return true;
  }
  public boolean onStopJob(JobParameters j){return true;}
 }
 public static class Receipt extends BroadcastReceiver{
  public void onReceive(Context c,Intent i){
   String id=i.getStringExtra("cmd");int part=i.getIntExtra("part",-1);if(id==null||part<0)return;
   boolean delivered="delivered".equals(i.getAction());
   if(delivered){
    try{SmsMessage msg=SmsMessage.createFromPdu(i.getByteArrayExtra("pdu"),i.getStringExtra("format"));if(msg==null||msg.getStatus()!=0)return;}catch(Exception e){return;}
   }
   String state=delivered?"DELIVERED":getResultCode()==RESULT_OK?"SENT":"FAILED";
   try{
    String k="event."+id+"."+part+"."+state;
    prefs(c).edit().putString(k,new JSONObject().put("id",id).put("part",part).put("state",state).toString()).commit();
    schedule(c,false);
   }catch(Exception ignored){}
  }
 }
 PendingIntent receipt(String id,int part,String kind){
  Intent i=new Intent(this,Receipt.class).setAction(kind).setData(Uri.parse("cfbridge://receipt/"+Uri.encode(id)+"/"+part)).putExtra("cmd",id).putExtra("part",part);
  return PendingIntent.getBroadcast(this,0,i,PendingIntent.FLAG_ONE_SHOT|("sent".equals(kind)?PendingIntent.FLAG_IMMUTABLE:PendingIntent.FLAG_MUTABLE));
 }
 int line(){
  if(!ok(this,PHONE))return -1;
  List<SubscriptionInfo> sims=getSystemService(SubscriptionManager.class).getActiveSubscriptionInfoList();
  if(sims==null||sims.size()!=1)return -1;
  return sims.get(0).getSubscriptionId();
 }
 void send(JSONObject cmd,int sub)throws Exception{
  String id=cmd.getString("id"),phone=Policy.phone(cmd.getString("target")),body=cmd.getString("text");
  if(phone.isEmpty()||sub<0||sub!=line()||!ok(this,SEND)||prefs(this).contains("used."+id))throw new IOException();
  SmsManager m=getSystemService(SmsManager.class).createForSubscriptionId(sub);
  ArrayList<String> segments=m.divideMessage(body);
  if(segments.size()>6||segments.isEmpty())throw new IOException();
  ArrayList<PendingIntent> sent=new ArrayList<>(),delivered=new ArrayList<>();
  for(int j=0;j<segments.size();j++){sent.add(receipt(id,j,"sent"));delivered.add(receipt(id,j,"delivered"));}
  JSONObject result=api(this,"start",new JSONObject().put("id",id).put("parts",segments.size()).put("digest",cmd.getString("digest")));
  if(!result.optBoolean("ok")||line()!=sub||!prefs(this).edit().putBoolean("used."+id,true).commit())throw new IOException();
  if(segments.size()==1)m.sendTextMessage(phone,null,body,sent.get(0),delivered.get(0));
  else m.sendMultipartTextMessage(phone,null,segments,sent,delivered);
 }
 LinearLayout box;TextView status;SharedPreferences p;
 int dp(int d){return Math.round(getResources().getDisplayMetrics().density*d);}
 TextView label(String t,int size,int color){
  TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(color);v.setPadding(0,dp(9),0,dp(9));v.setLineSpacing(dp(2),1.1f);box.addView(v);return v;
 }
 void button(String text,Runnable op){
  Button b=new Button(this);b.setText(text);b.setTextSize(16);b.setTextColor(Color.WHITE);
  GradientDrawable shape=new GradientDrawable();shape.setColor(0xff145950);shape.setCornerRadius(dp(15));b.setBackground(shape);
  LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(52));lp.topMargin=dp(9);box.addView(b,lp);b.setOnClickListener(v->op.run());
 }
 void alert(String s){if(!isFinishing()&&!isDestroyed())status.setText(s);}
 interface Action {String run()throws Exception;}
 void runTask(Action task){
  alert("در حال ارتباط با سرور…");
  worker.execute(()->{try{String s=task.run();runOnUiThread(()->{if(!isDestroyed()){render();alert(s);}});}
    catch(Exception e){runOnUiThread(()->alert("انجام نشد. اتصال، مجوزها و اعتبار درخواست را بررسی کنید. "+(e.getMessage()!=null&&e.getMessage().matches("HTTP [0-9]{3}")?e.getMessage():"")));}});
 }
 void review(){
  if(!ok(this,PHONE)||!ok(this,SEND)){requestPermissions(new String[]{PHONE,SEND},2);return;}
  runTask(()->{
   int sub=line();if(sub<0)return "ارسال فقط با یک خط فعال ممکن است.";
   JSONObject c=api(this,"poll",new JSONObject()).optJSONObject("command");if(c==null)return "درخواست ارسالی در صف نیست.";
   String target=Policy.phone(c.getString("target")),body=c.getString("text");
   if(!target.equals(c.getString("target"))||!Policy.safe(body)||body.matches("(?s).*[\\u202A-\\u202E\\u2066-\\u2069].*"))return "این درخواست مجاز نیست.";
   int count=getSystemService(SmsManager.class).createForSubscriptionId(sub).divideMessage(body).size();
   runOnUiThread(()->{if(isDestroyed()||isFinishing())return;
    new AlertDialog.Builder(this).setTitle("ارسال با خط فعال؟").setMessage("گیرنده\n\u200e"+target+"\n\n"+body+"\n\nتعداد بخش‌ها "+count+" • هزینه طبق تعرفهٔ خط")
    .setNegativeButton("رد کردن",(d,w)->runTask(()->{api(this,"reject",new JSONObject().put("id",c.getString("id")));return "درخواست رد شد.";}))
    .setNeutralButton("بعداً",null).setPositiveButton("ارسال پیامک",(d,w)->runTask(()->{send(c,sub);return "درخواست به سیستم پیامک تحویل شد. نتیجه را از CF بررسی کنید.";})).show();});
   return "درخواست نیاز به تأیید شما دارد.";
  });
 }
 void render(){
  box.removeAllViews();
  label("CF   /   پیامک",29,0xff123c36).setTypeface(Typeface.DEFAULT_BOLD);
  status=label("اتصال امن به سرور شخصی",15,0xff196456);
  if(!p.contains("key")){
   label("اتصال گوشی",21,0xff143a35);
   label("در CF ابزار sms_pair_start را اجرا کنید. فقط پیوند دریافت‌شده از سرور خودتان را اینجا بچسبانید. اتصال، اجازهٔ خواندن یا ارسال نمی‌دهد.",16,0xff385755);
   EditText edit=new EditText(this);edit.setSingleLine();edit.setTextDirection(View.TEXT_DIRECTION_LTR);edit.setHint("https://…/cf-sms/v1#…");edit.setInputType(129);box.addView(edit);
   button("بررسی سرور",()->{
    String value=edit.getText().toString().trim();
    if(!value.matches("https://[a-zA-Z0-9.-]+/cf-sms/v1#[A-Za-z0-9_-]{32,100}")){alert("پیوند کامل را وارد کنید.");return;}
    String[] a=value.split("#");
    new AlertDialog.Builder(this).setTitle("این سرور متعلق به شماست؟").setMessage(a[0]).setNegativeButton("لغو",null).setPositiveButton("اتصال",(d,i)->runTask(()->{
     String token=call(a[0],"pair",a[1],new JSONObject()).getString("key");
     if(!p.edit().putString("base",a[0]).putString("key",seal(token,true)).commit())throw new IOException();
     schedule(this,true);return "گوشی متصل شد. شماره‌های مجاز را انتخاب کنید.";
    })).show();
   });return;
  }
  label(p.getString("base",""),13,0xff395b56).setTextDirection(View.TEXT_DIRECTION_LTR);
  long seen=p.getLong("seen",0);
  label(seen==0?"هنوز بررسی نشده":"آخرین ارتباط   "+java.text.DateFormat.getDateTimeInstance().format(new Date(seen)),14,0xff47645c);
  if(p.getBoolean("pending",false))label("یک درخواست ارسال در انتظار شماست",16,0xff9a4810);
  button("بررسی و تأیید ارسال",this::review);
  button("همگام‌سازی و بررسی صف",()->runTask(()->"بررسی تمام شد. تعداد ردیف‌های بررسی‌شده در سرور "+sync(this)));
  label("گفتگوهای مجاز",21,0xff123c36);
  label("شماره‌های شخصی را هر کدام در یک سطر بنویسید. با روشن کردن همگام‌سازی، سابقهٔ پیامک‌های دریافتی و ارسالی این شماره‌ها و پیام‌های جدید به سرور منتقل می‌شود. فیلتر محلی پیام‌های حساس ممکن است خطا کند. شماره‌های بانکی یا ورود به حساب را وارد نکنید.",15,0xff385755);
  EditText list=new EditText(this);list.setHint("+98…");list.setMinLines(2);list.setMaxLines(5);list.setTextDirection(View.TEXT_DIRECTION_LTR);list.setText(String.join("\n",p.getStringSet("numbers",Collections.emptySet())));box.addView(list);
  button("ذخیره و روشن کردن همگام‌سازی",()->{
   Set<String> nums=new HashSet<>();
   for(String v:list.getText().toString().split("\n"))if(!v.trim().isEmpty()){String n=Policy.phone(v.trim());if(n.isEmpty()){alert("شماره نامعتبر است. شمارهٔ کامل را وارد کنید.");return;}nums.add(n);}
   if(nums.isEmpty()){alert("دست‌کم یک شماره انتخاب کنید.");return;}
   if(!ok(this,READ)){requestPermissions(new String[]{READ,RECEIVE},1);return;}
   p.edit().putBoolean("on",true).putStringSet("numbers",nums).putLong("cursor",0).apply();
   runTask(()->{sync(this);return "همگام‌سازی روشن است.";});
  });
  if(p.getBoolean("on",false))button("توقف همگام‌سازی",()->{p.edit().putBoolean("on",false).apply();render();alert("همگام‌سازی متوقف شد. آرشیو سرور حفظ شده است.");});
  label("توقف یا قطع اتصال، آرشیو قبلی سرور را پاک نمی‌کند. برای حذف آن از sms_archive_clear استفاده کنید.",14,0xff596960);
  button("قطع اتصال",()->new AlertDialog.Builder(this).setMessage("اتصال این گوشی لغو شود؟").setNegativeButton("بازگشت",null).setPositiveButton("قطع", (d,v)->{
   p.edit().putBoolean("on",false).apply();
   runTask(()->{boolean done=true;try{api(this,"unlink",new JSONObject());}catch(Exception e){done=false;}
    getSystemService(JobScheduler.class).cancelAll();p.edit().clear().commit();return done?"اتصال لغو شد.":"ارتباط محلی قطع شد. در CF ابزار sms_device_revoke را اجرا کنید.";});
  }).show());
 }
 public void onRequestPermissionsResult(int code,String[] perms,int[] result){
  super.onRequestPermissionsResult(code,perms,result);
  if(code==1)alert(ok(this,READ)?"برای تأیید، ذخیره را دوباره بزنید.":"مجوز خواندن اعطا نشد. دسترسی در تنظیمات برنامه را بررسی کنید.");
  if(code==2)alert(ok(this,PHONE)&&ok(this,SEND)?"اکنون بررسی و تأیید ارسال را بزنید.":"مجوز ارسال یا شناسایی خط در دسترس نیست.");
 }
 public void onCreate(Bundle saved){
  super.onCreate(saved);p=prefs(this);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  
  ScrollView s=new ScrollView(this);s.setBackgroundColor(0xfff3f8f6);s.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
  s.setOnApplyWindowInsetsListener((v,i)->{Insets a=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());v.setPadding(a.left,a.top,a.right,a.bottom);return i;});
  box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(22),dp(16),dp(22),dp(32));s.addView(box);setContentView(s);s.post(()->{if(s.getWindowInsetsController()!=null)s.getWindowInsetsController().setSystemBarsAppearance(24,24);});render();
 }
}
