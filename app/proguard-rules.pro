# WorkManager persists these names in its database and uses the public constructor on restart.
-keep,allowoptimization class com.pampa.store.work.UpdateCheckWorker,
    com.pampa.store.account.PeoplePollWorker,
    dev.antigravity.fluidengine.people.PeopleOutboxWorker,
    dev.antigravity.fluidengine.account.host.backup.StoreBackupWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Manifest components (including both Store IPC providers and PampaFcmService) use AGP's generated rules.
# FluidTransferWorker is kept via WorkManager's consumer -keepnames rule for ListenableWorker subclasses.
# CameraX and kotlinx.serialization ship consumer rules. ZXing and StoreBackupJob are called directly.
# engine-account supplies the ServiceLoader rules and lets R8 shrink Bouncy Castle's lightweight API.

# B1. Il provider BC risolve questi nomi da stringhe. Conscrypt ha le sue regole nella AAR.
-keep,allowoptimization class org.bouncycastle.jcajce.provider.asymmetric.RSA$Mappings {
    public <init>();
    public void configure(...);
}
-keep,allowoptimization class org.bouncycastle.jcajce.provider.asymmetric.rsa.KeyFactorySpi {
    public <init>();
    public java.security.PublicKey generatePublic(...);
}
# Registrazione esplicita da JNI_OnLoad (spake2_jni.cpp).
-keep,allowoptimization class io.github.muntashirakon.crypto.spake2.Spake2Context {
    native <methods>;
}
