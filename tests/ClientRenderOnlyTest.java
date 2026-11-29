package com.trailrework;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 0.20.6: the server only says WHERE. Everything the eye sees - the shape of the smoke, how many blobs there are,
 * how fast they change - is decided on the client, once per frame.
 *
 * <p>The trails (aero / launcher smoke / flare / missile / rocket) are drawn entirely by {@link TrailRenderer},
 * which {@link TrailRework} only registers in its client branch. A server running this mod never loads that class,
 * never reads a trail profile and never sends anything about a puff: the trails of a body are computed from the
 * body's own movement on each client. The one thing the server does send is the sonic cloud anchor (spawn, pose,
 * dismiss), which is a position - the cloud's shape, flicker and timing are local.
 *
 * <p>This test keeps that split honest. It reads the built jar (never the sources) and asserts that
 *   - the render path carries no server / network reference,
 *   - the classes a server must load carry no client reference,
 *   - the ribbon is drawn from a render stage event, i.e. per frame instead of per tick.
 */
public final class ClientRenderOnlyTest {
   private static final List<String> FAILURES = new ArrayList<>();

   /** Client only: drawing, storing and the GUI helper. None of these may know about a server. */
   private static final String[] RENDER_PATH = {
      "com/trailrework/TrailRenderer",
      "com/trailrework/TrailStore",
      "com/trailrework/AeroSmoker",
      "com/trailrework/TrailParticles",
      "com/trailrework/TrailShaders",
      "com/trailrework/TrailCommand"
   };

   /** Loaded on both sides by {@link TrailRework}: must stay free of client classes so a server can load them. */
   private static final String[] SHARED = {
      "com/trailrework/TrailSettings",
      "com/trailrework/SonicCluster",
      "com/trailrework/SonicProfiles",
      "com/trailrework/SonicBoomServer",
      "com/trailrework/SonicRules",
      "com/trailrework/SableSubLevels",
      "com/trailrework/SableBlueprintAdapter"
   };

   /** A real game server, its players and its packets. {@code net/minecraft/server/packs} is a resource pack, not
    *  a server, so it is deliberately not matched here (TrailShaders asks a ResourceProvider for its shader). */
   private static final String[] SERVER_MARKERS = {
      "SonicPayload",
      "SonicNetwork",
      "SonicBoomServer",
      "net/minecraft/server/level/ServerLevel",
      "net/minecraft/server/MinecraftServer",
      "ServerPlayer",
      "PacketDistributor",
      "IPayloadContext"
   };

   public static void main(String[] args) throws Exception {
      Path jar = jarPath();
      System.out.println("  jar = " + jar.getFileName());

      for (String name : RENDER_PATH) {
         byte[] bytes = read(jar, name);
         int hits = 0;

         for (String marker : SERVER_MARKERS) {
            hits += count(bytes, marker);
         }

         check("render path " + simple(name) + " never touches a server", hits, 0.0);
      }

      for (String name : SHARED) {
         byte[] bytes = read(jar, name);
         check("shared " + simple(name) + " never touches a client", count(bytes, "net/minecraft/client"), 0.0);
         check("shared " + simple(name) + " never touches the renderer", count(bytes, "com/trailrework/TrailRenderer"), 0.0);
      }

      // the smoke is rebuilt for every frame from the stored samples, not once per tick: that is what makes it
      // smooth without asking the server for anything
      check(
         "the ribbon is drawn per frame (render stage event)",
         count(read(jar, "com/trailrework/TrailRenderer"), "RenderLevelStageEvent") > 0 ? 1.0 : 0.0,
         1.0
      );
      // and a puff is a drawing decision, so the settings that shape it must live in the same class the renderer uses
      byte[] settings = read(jar, "com/trailrework/TrailSettings");
      check("the puff envelope is a client side function", count(settings, "puffFade") > 0 ? 1.0 : 0.0, 1.0);
      // nothing on the render path may be a network payload (a server sending per puff data would be the opposite)
      check("the render path has no packet type", count(read(jar, "com/trailrework/TrailRenderer"), "CustomPacketPayload"), 0.0);

      System.out.println();
      if (FAILURES.isEmpty()) {
         System.out.println("ALL CLIENT RENDER ONLY CHECKS PASSED");
      } else {
         System.out.println(FAILURES.size() + " CLIENT RENDER ONLY CHECK(S) FAILED");

         for (String failure : FAILURES) {
            System.out.println("  " + failure);
         }

         System.exit(1);
      }
   }

   private static byte[] read(Path jar, String className) throws Exception {
      try (ZipFile zip = new ZipFile(jar.toFile())) {
         ZipEntry entry = zip.getEntry(className + ".class");
         if (entry == null) {
            throw new IllegalStateException(className + ".class is missing from " + jar);
         }

         try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
         }
      }
   }

   /** Counts the occurrences of an ASCII marker inside a class file (the constant pool stores plain UTF-8). */
   private static int count(byte[] bytes, String marker) {
      byte[] needle = marker.getBytes(java.nio.charset.StandardCharsets.UTF_8);
      int hits = 0;

      for (int i = 0; i + needle.length <= bytes.length; i++) {
         boolean hit = true;

         for (int k = 0; k < needle.length; k++) {
            if (bytes[i + k] != needle[k]) {
               hit = false;
               break;
            }
         }

         if (hit) {
            hits++;
            i += needle.length - 1;
         }
      }

      return hits;
   }

   private static String simple(String className) {
      return className.substring(className.lastIndexOf('/') + 1);
   }

   private static Path jarPath() {
      String path = System.getProperty("trailrework.jar");
      if (path != null && !path.isBlank()) {
         return Path.of(path);
      }

      throw new IllegalStateException("pass -Dtrailrework.jar=<trail_rework-x.y.z.jar>");
   }

   private static void check(String name, double actual, double expected) {
      boolean ok = Math.abs(actual - expected) < 1.0E-6;
      System.out.println("  " + (ok ? "ok  " : "FAIL") + " " + name + "  expected=" + expected + " actual=" + actual);
      if (!ok) {
         FAILURES.add(name + ": expected " + expected + ", got " + actual);
      }
   }
}
