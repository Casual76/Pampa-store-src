# Solo nella release QA. L'APK strumentale chiama direttamente questi ingressi.
# R8 può ottimizzarne il corpo, senza regole aggiuntive per BC, TLS o le funzioni native.
-keep,allowoptimization class com.pampa.store.watch.adb.LibAdbSession {
    public <init>();
    public java.lang.String pairOverTls(java.net.Socket, java.lang.String);
    public void close();
}
-keep,allowoptimization class com.pampa.store.watch.adb.WatchAdbHost {
    public <init>();
    public java.security.PrivateKey getPrivateKey();
    public java.security.cert.X509Certificate getCertificate();
    public void close();
}
-keep,allowoptimization class io.github.muntashirakon.adb.PairingAuthCtx {
    public static *** createBob(byte[]);
    public byte[] getMsg();
    public boolean initCipher(byte[]);
    public byte[] encrypt(byte[]);
    public byte[] decrypt(byte[]);
    public void destroy();
}
