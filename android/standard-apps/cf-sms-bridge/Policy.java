package dev.capabilityfabric.sms;

import java.util.Locale;
public final class Policy {
 static String digits(String s) {
  StringBuilder b = new StringBuilder();
  for (char c : s.toCharArray()) { int n=Character.digit(c,10); b.append(n<0?c:(char)('0'+n)); }
  return b.toString();
 }
 static String phone(String s) {
  if(s==null)return "";
  String v=digits(s).replaceAll("[ ()-]","");
  if(v.matches("09[0-9]{9}"))v="+98"+v.substring(1);
  return v.matches("\\+[1-9][0-9]{9,14}")?v:"";
 }
 static boolean safe(String s) {
  if(s==null||s.trim().isEmpty()||s.length()>3000)return false;
  String v=digits(s).toLowerCase(Locale.ROOT).replaceAll("[\\p{Cf}\\p{M}]","").replace('ك','ک').replace('ي','ی');
  return !v.matches("(?s).*(رمز|ورود|تایید|تأیید|کد|گذرواژه|بازیابی|یکبار|otp|pass(word|code)?|sign.?in|login|verif|secure|token|code|pin\\b|authentic|recover|(?:[0-9][\\s.-]*){4}).*");
 }
}
