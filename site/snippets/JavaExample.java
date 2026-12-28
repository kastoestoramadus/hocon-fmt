import eu.ww86.hoconfmt.java.HoconFmt;
import eu.ww86.hoconfmt.java.Verdict;

public final class JavaExample {
    public static void main(String[] args) {
        Verdict verdict = HoconFmt.check("""
          app {
                name : "demo"
            port=8080
              hosts=["a.example.com" ,"b.example.com"]
                timeout :   30s
          }
        """);
        System.out.println(verdict);
    }
}
