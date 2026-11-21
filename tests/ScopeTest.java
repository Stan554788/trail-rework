package com.trailrework;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

public final class ScopeTest {
   public static void main(String[] var0) throws Exception {
      Path var1 = Path.of(System.getProperty("trailrework.config", "dist/trail_rework.default.json"));
      JsonObject var2 = JsonParser.parseString(Files.readString(var1, StandardCharsets.UTF_8)).getAsJsonObject();
      System.out.println("  config = " + var1);
      check("taov_rocket_trail is off", flag(var2, "taov_rocket_trail"), false);
      check("aerodynamic is on", flag(var2, "aerodynamic"), true);
      check("particle fed ribbons are on", flag(var2, "particle_trails"), true);
      check("fire control virtual trails are on", flag(var2, "virtual_trail"), true);
      check("explosion replacement is on", flag(var2, "explosion"), true);
      int var3 = 0;
      int var4 = 0;

      for (JsonElement var6 : var2.getAsJsonArray("drivers")) {
         JsonObject var7 = var6.getAsJsonObject();

         for (JsonElement var9 : var7.getAsJsonArray("entity_types")) {
            var3++;
            if (!var9.getAsString().startsWith("mianbaos_modernwarfare:")) {
               var4++;
               System.out.println("    foreign driver entity: " + var9.getAsString());
            }
         }
      }

      check("driver entity types", var3, 84.0);
      check("foreign driver entity types", var4, 0.0);
      int var15 = 0;
      int var16 = 0;
      JsonObject var17 = var2.getAsJsonObject("particle_trails");

      for (String var11 : new String[]{"sources", "source_patterns", "tap_sources"}) {
         if (var17.has(var11)) {
            for (JsonElement var14 : var17.getAsJsonArray(var11)) {
               var15++;
               if (!var14.getAsString().startsWith("mianbaos_modernwarfare:")) {
                  var16++;
                  System.out.println("    foreign particle source: " + var14.getAsString());
               }
            }
         }
      }

      check("particle ids that count as bread trails", var15 > 0 ? 1.0 : 0.0, 1.0);
      check("foreign particle ids", var16, 0.0);
      System.out.println("all scope checks passed");
   }

   private static boolean flag(JsonObject var0, String var1) {
      JsonObject var2 = var0.getAsJsonObject(var1);
      return var2 != null && var2.has("enabled") && var2.get("enabled").getAsBoolean();
   }

   private static void check(String var0, boolean var1, boolean var2) {
      if (var1 != var2) {
         System.out.println("FAILED: " + var0 + ": expected " + var2 + ", got " + var1);
         System.exit(1);
      }

      System.out.println(String.format(Locale.ROOT, "  %-38s %s", var0, var1));
   }

   private static void check(String var0, double var1, double var3) {
      double var5 = 1.0E-6 + Math.abs(var3) * 1.0E-6;
      if (Math.abs(var1 - var3) > var5) {
         System.out.println("FAILED: " + var0 + ": expected " + var3 + ", got " + var1);
         System.exit(1);
      }

      System.out.println(String.format(Locale.ROOT, "  %-38s %.0f", var0, var1));
   }

   private ScopeTest() {
   }
}
