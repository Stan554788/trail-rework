package com.trailrework;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 0.8.4：「物理体簇」= 用电机、焊枪之类把好几个物理体连成一台机器时，它们在客户端看起来的那一团。
 *
 * <p>判定<b>只用几何</b>：两个体的外接盒间距不超过 {@code sonic_boom.cluster_link_distance}（默认 2.5 格）
 * 就算连在一起，然后取连通分量。焊接是贴着的（间距 0），电机两头也基本贴着，所以这个近似够用，
 * 而且**不需要服务端配合** —— 客户端本来就拿不到 Sable/Synaxis 的约束图（那是服务端物理），
 * 只拿得到每个物理体的位姿和包围盒。
 *
 * <p>已知近似：两架真的停得极近（盒间距 ≤ 阈值）的飞机会被算成一簇。想更严格就把
 * {@code cluster_link_distance} 调小（0 = 只合并盒子重叠的）；调整器界面上会显示这一簇有几个体，
 * 一眼就能看出有没有并过头。
 */
final class SonicCluster {
   private SonicCluster() {
   }

   static double linkDistance() {
      TrailConfig.SonicBoomSettings settings = TrailConfig.sonicBoom();
      return settings == null ? 2.5 : Math.max(0.0, settings.clusterLinkDistance);
   }

   /** 用这一帧的物理体快照，求 {@code seed} 所在的簇（按 UUID 字符串排序，第 0 个最小）。 */
   static List<UUID> membersOf(UUID seed) {
      // 0.16.1：走 ClientBodies 而不是直接 SonicBoom.live() —— SonicBoom 是纯客户端类，
      // 专用服务器上执行到它就会把 ClientLevel 加载起来（FML 的 RuntimeDistCleaner 会抛）。
      // 服务端这里拿到的是空表，于是「簇 = 它自己」，正好是服务端能知道的部分。
      return members(seed, ClientBodies.all(), linkDistance());
   }

   /** 两个盒子的表面距离（重叠就是 0）；从 {@code SonicBoom} 搬过来的，因为服务端也要算簇。 */
   static double separation(SableSubLevels.Body first, SableSubLevels.Body second) {
      double dx = Math.max(0.0, Math.abs(first.cx() - second.cx()) - (first.sx() + second.sx()) * 0.5);
      double dy = Math.max(0.0, Math.abs(first.cy() - second.cy()) - (first.sy() + second.sy()) * 0.5);
      double dz = Math.max(0.0, Math.abs(first.cz() - second.cz()) - (first.sz() + second.sz()) * 0.5);
      return Math.sqrt(dx * dx + dy * dy + dz * dz);
   }

   /** 纯函数版本（无头测试直接调）。 */
   static List<UUID> members(UUID seed, Collection<SableSubLevels.Body> bodies, double link) {
      List<UUID> out = new ArrayList<>();
      if (seed == null) {
         return out;
      }

      if (bodies == null || bodies.isEmpty()) {
         out.add(seed);
         return out;
      }

      Map<UUID, SableSubLevels.Body> byId = new LinkedHashMap<>();
      for (SableSubLevels.Body body : bodies) {
         if (body != null && body.id() != null) {
            byId.put(body.id(), body);
         }
      }

      if (!byId.containsKey(seed)) {
         out.add(seed);
         return out;
      }

      Set<UUID> seen = new HashSet<>();
      Deque<UUID> queue = new ArrayDeque<>();
      seen.add(seed);
      queue.add(seed);

      while (!queue.isEmpty()) {
         UUID current = queue.removeFirst();
         SableSubLevels.Body body = byId.get(current);
         out.add(current);
         if (body == null) {
            continue;
         }

         for (SableSubLevels.Body other : byId.values()) {
            if (seen.contains(other.id())) {
               continue;
            }

            if (separation(body, other) <= link) {
               seen.add(other.id());
               queue.add(other.id());
            }
         }
      }

      out.sort(SonicCluster::compare);
      return out;
   }

   /** 稳定排序：按 UUID 字符串比，跨会话/跨机器都一样，这样「键」才是可复现的。 */
   static int compare(UUID first, UUID second) {
      return first.toString().compareTo(second.toString());
   }

   /** 簇里最小的 UUID 字符串（编辑新簇时用这个当键）。 */
   static String key(List<UUID> members) {
      if (members == null || members.isEmpty()) {
         return null;
      }

      UUID smallest = null;
      for (UUID member : members) {
         if (member != null && (smallest == null || compare(member, smallest) < 0)) {
            smallest = member;
         }
      }

      return smallest == null ? null : smallest.toString();
   }

   /** 界面上显示的那一行：几个体 + 最大跨度。 */
   static String describe(List<UUID> members) {
      if (members == null || members.isEmpty()) {
         return "物理体簇：1 个（没读到物理体）";
      }

      double largest = 0.0;
      for (UUID member : members) {
         SableSubLevels.Body body = ClientBodies.get(member);
         if (body != null) {
            largest = Math.max(largest, body.largest());
         }
      }

      String extra = members.size() > 1 ? "（含点击的那个）" : "（这一个没连别的体）";
      return "物理体簇 "
         + members.size()
         + " 个"
         + extra
         + (largest > 0.0 ? " · 最大跨度 " + String.format(java.util.Locale.ROOT, "%.1f", largest) + " 格" : "");
   }

   // ------------------------------------------------------------------------------------------
   // 结构指纹（0.10.0）：让「按簇调的参数」能跟着蓝图 / 复制粘贴走
   // ------------------------------------------------------------------------------------------

   /**
    * 簇的**结构指纹**：只由「几个体 + 它们的相对位置 + 各自包围盒尺寸」算出来的字符串。
    *
    * <p>为什么需要：{@link SonicProfiles} 是按**物理体 UUID** 记参数的，而 sable-photomancy 把物理体
    * 存成蓝图、再放出来时 UUID 全是新的 —— 参数就丢了。几何形状是蓝图里唯一**一定被保留**的东西，
    * 所以用几何当第二把钥匙：同型机体（同一个蓝图、复制粘贴、拆了重拼）指纹相同，参数自动接上。
    *
    * <p>细节：
    * <ul>
    *   <li>以簇的**质心**为原点，所以整体平移不影响（蓝图放到哪都一样）；</li>
    *   <li>枚举绕 Y 轴 0/90/180/270 四个旋转（连同 sx/sz 互换），取字典序最小的那串 ——
    *       蓝图转 90° 放下也认得；</li>
    *   <li>坐标/尺寸圆整到 0.1 再拼字符串，吸收浮点误差（放置精度是格，0.1 足够）；</li>
    *   <li>镜像翻转不处理（蓝图工具目前不做镜像）。</li>
    * </ul>
    *
    * @param members 簇成员（{@link #membersOf(UUID)} 的结果）
    * @param bodies  这一帧的物理体快照
    * @return 指纹；读不到任何体时返回 {@code "none"}（调用方应视为「没有指纹」）
    */
   static String designKey(List<UUID> members, Collection<SableSubLevels.Body> bodies) {
      if (members == null || members.isEmpty() || bodies == null || bodies.isEmpty()) {
         return "none";
      }

      Map<UUID, SableSubLevels.Body> byId = new LinkedHashMap<>();
      for (SableSubLevels.Body body : bodies) {
         if (body != null && body.id() != null) {
            byId.put(body.id(), body);
         }
      }

      List<SableSubLevels.Body> list = new ArrayList<>();
      for (UUID member : members) {
         SableSubLevels.Body body = byId.get(member);
         if (body != null) {
            list.add(body);
         }
      }

      if (list.isEmpty()) {
         return "none";
      }

      double centerX = 0.0;
      double centerY = 0.0;
      double centerZ = 0.0;
      for (SableSubLevels.Body body : list) {
         centerX += body.cx();
         centerY += body.cy();
         centerZ += body.cz();
      }

      centerX /= list.size();
      centerY /= list.size();
      centerZ /= list.size();

      String best = null;
      for (int turn = 0; turn < 4; turn++) {
         List<String> parts = new ArrayList<>(list.size());
         for (SableSubLevels.Body body : list) {
            double dx = body.cx() - centerX;
            double dy = body.cy() - centerY;
            double dz = body.cz() - centerZ;
            double rx;
            double rz;
            double sx;
            double sz;
            switch (turn) {
               case 1 -> {
                  rx = dz;
                  rz = -dx;
                  sx = body.sz();
                  sz = body.sx();
               }
               case 2 -> {
                  rx = -dx;
                  rz = -dz;
                  sx = body.sx();
                  sz = body.sz();
               }
               case 3 -> {
                  rx = -dz;
                  rz = dx;
                  sx = body.sz();
                  sz = body.sx();
               }
               default -> {
                  rx = dx;
                  rz = dz;
                  sx = body.sx();
                  sz = body.sz();
               }
            }

            parts.add(
               round(rx) + "," + round(dy) + "," + round(rz) + "/" + round(sx) + "," + round(body.sy()) + "," + round(sz)
            );
         }

         parts.sort(null);
         String candidate = list.size() + "#" + String.join("|", parts);
         if (best == null || candidate.compareTo(best) < 0) {
            best = candidate;
         }
      }

      return best;
   }

   /** 当前这一帧、{@code seed} 所在簇的结构指纹（读不到体时是 {@code "none"}）。 */
   static String designKeyFor(UUID seed) {
      List<UUID> members = membersOf(seed);
      return designKey(members, ClientBodies.all());
   }

   /** 圆整到 0.1 并消掉 -0.0（否则 0 和 -0 会拼出两个不同的指纹）。 */
   static String round(double value) {
      double snapped = Math.round(value * 10.0) / 10.0;
      if (Math.abs(snapped) < 0.05) {
         snapped = 0.0;
      }

      return String.format(java.util.Locale.ROOT, "%.1f", snapped);
   }
}
