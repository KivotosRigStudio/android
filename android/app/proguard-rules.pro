-keepclasseswithmembernames,includedescriptorclasses class io.github.kivotos.studio.AstcDecoder { native <methods>; }

# Conscrypt ships KitKat adapters; the app requires API 30.
-dontwarn com.android.org.conscrypt.SSLParametersImpl
-dontwarn org.apache.harmony.xnet.provider.jsse.SSLParametersImpl
-keep class io.github.kivotos.studio.UnityBundleBridge {
    public static <methods>;
}

# Separately versioned nested preview ABI; the C11 capability stays closed.
-keep class io.github.kivotos.studio.UnityNestedJniV1 {
    public static int capabilityV1();
    public static byte[] claimDraftV1(int,java.lang.String);
    public static boolean isCurrentV1(int,java.lang.String);
    public static byte[] takeBundleV1(int,java.lang.String,java.lang.String);
    public static boolean finishV1(int,java.lang.String);
}
# Independent scoped Android V2.1 transport: no rules for issuance or legacy bridge.
-keep class io.github.kivotos.studio.UnityScopedCutJniV2 {
    public static boolean beginV2(int,java.lang.String,java.lang.String);
    public static boolean isCurrentV2(int,java.lang.String,java.lang.String);
    public static byte[] takeV2(int,java.lang.String,java.lang.String,int,java.lang.String,int);
    public static boolean matchesTransferV2(int,java.lang.String,java.lang.String,int,java.lang.String,int,java.lang.String);
    public static boolean ackV2(int,java.lang.String,java.lang.String,int,java.lang.String,int,java.lang.String);
    public static boolean finishV2(int,java.lang.String,java.lang.String);
}
