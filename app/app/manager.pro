# The root module launches these helpers by class name through app_process.
-keep public class com.adguardhome.android.* {
    public static void main(java.lang.String[]);
}
