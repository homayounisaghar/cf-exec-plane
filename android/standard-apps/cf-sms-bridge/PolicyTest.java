package dev.capabilityfabric.sms;
class PolicyTest {
 public static void main(String[] args) {
  for(String s:new String[]{"کد تست","۱۲۳۴","٤-٥-٦-٧","Your sign in code","رمز ورود","1 2 3 4","OTP",""})
   if(Policy.safe(s))throw new AssertionError(s);
  if(!Policy.safe("سلام فردا ساعت ۹ میام")||!Policy.phone("۰۹۱۲۱۲۳۴۵۶۷").equals("+989121234567")||!Policy.phone("1000").isEmpty())throw new AssertionError();
 }
}
