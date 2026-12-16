# The daemon is started by name through app_process.
-keep class com.libai4hao.mingji.probe.ProbeMain { public static void main(java.lang.String[]); }
-keep class com.libai4hao.mingji.probe.IProbeService { *; }
-keep class com.libai4hao.mingji.probe.IProbeService$* { *; }
