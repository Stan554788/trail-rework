import com.trailrework.TrailSettings;

public final class TrailMathTest {
   public static void main(String[] var0) {
      TrailSettings var1 = TrailSettings.defaults("aero");
      var1.fadeInTicks = 20.0;
      var1.neckTicks = 2.0;
      var1.widthStart = 0.08;
      var1.widthEnd = 0.62;
      var1.alphaMax = 190.0;
      System.out.println("appear(0)=" + var1.appear(0.0));
      System.out.println("appear(1)=" + var1.appear(1.0));
      System.out.println("appear(5)=" + var1.appear(5.0));
      System.out.println("appear(10)=" + var1.appear(10.0));
      System.out.println("appear(20)=" + var1.appear(20.0));
      System.out.println("neck(0)=" + var1.neck(0.0) + " neck(0.5)=" + var1.neck(0.5) + " neck(2)=" + var1.neck(2.0));
      double var2 = var1.appear(2.0);
      double var4 = var1.neck(0.4);
      System.out.println("grow(2 ticks)=" + var2 + " widthFactor(tip)=" + (0.35 + 0.65 * var4) + " alphaFactor(tip)=" + (0.55 + 0.45 * var4));
      System.out.println("alpha(t=0,age=0.4,scale=grow*af)=" + var1.alpha(0.0, 0.4, var2 * (0.55 + 0.45 * var4)));
      System.out.println("alpha(t=0.5,age=100,scale=1)=" + var1.alpha(0.5, 100.0, 1.0));
      System.out.println("width(0)=" + var1.width(0.0) + " width(1)=" + var1.width(1.0));

      for (double var9 : new double[]{3.0, 12.0, 14.0, 40.0, 50.0, 100.0}) {
         double var11 = 2.0;
         double var13 = Math.max(var9, 12.0);
         double var15 = Math.min(220.0, Math.max(18.0, var13 * var11));
         double var17 = Math.max(1.5, Math.min(240.0, var15 * 0.22));
         int var19 = (int)Math.round(Math.max(2.0, Math.min(9.0, 2.0 + var15 / 12.0)));
         System.out.printf("power=%.0f visual=%.0f radius=%.0f core=%.1f clouds=%d puffScale=%.0f%n", var9, var13, var15, var17, var19, var15 * 1.7);
      }
   }
}
