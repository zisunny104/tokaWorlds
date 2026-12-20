package dev.toka.worlds;
import cn.nukkit.command.CommandSender;
import dev.toka.i18n.Messages;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;
public class RootEntryTest {
 @Test public void rootShowsGuidanceAndConsoleWindowRoutesRemainSafe() throws Exception {
  Main plugin=new Main();var field=Main.class.getDeclaredField("messages");field.setAccessible(true);
  field.set(plugin,new Messages(getClass().getClassLoader(),Files.createTempDirectory("world-entry"),"zh-TW",ignored->{}));
  List<String> messages=new ArrayList<>();AtomicBoolean allowed=new AtomicBoolean(true);
  CommandSender console=(CommandSender)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{CommandSender.class},(object,method,args)->{
   if(method.getName().equals("hasPermission"))return allowed.get();
   if(method.getName().equals("sendMessage")){messages.add(String.valueOf(args[0]));return null;}
   if(method.getReturnType()==boolean.class)return false;
   return null;
  });
  assertTrue(plugin.onCommand(console,null,"world",new String[0]));
  assertTrue(messages.stream().anyMatch(line->line.contains("/world help")));
  for(String action:List.of("admin","menu")){
   messages.clear();assertTrue(plugin.onCommand(console,null,"world",new String[]{action}));
   assertEquals(1,messages.size());assertTrue(messages.getFirst().contains("遊戲"));
  }
  allowed.set(false);messages.clear();plugin.onCommand(console,null,"world",new String[]{"admin"});
  assertEquals(1,messages.size());assertFalse(messages.getFirst().contains("遊戲"));
 }
}