# app_process looks up this entry point by name (wireless ADB).
-keep class io.github.jackwener.dsh.core.platform.LocalShellMain { public static void main(java.lang.String[]); }
# Instantiated by Shizuku by class name in the shell process
-keep class io.github.jackwener.dsh.core.platform.ShellUserService { *; }
# Vosk binds its API via JNA. Native entry points and structures use their original names.
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
# JNA includes optional desktop AWT helpers. Android does not provide these classes.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class ** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class io.github.jackwener.dsh.**$$serializer { *; }
# pdfbox-android: BouncyCastle (encrypted PDFs) and the JP2/JBIG2 image codecs are optional and not bundled
-dontwarn org.bouncycastle.**
-dontwarn com.gemalto.jp2.**
-dontwarn com.tom_roush.pdfbox.filter.**
# Apache MINA SSHD + net.i2p EdDSA (remote mode, #51): security-provider registrars, the NIO2 I/O factory and the
# Ed25519 provider are loaded by class name; optional integrations (BouncyCastle, APR, JMX, RMI, slf4j bindings) are absent.
-keep class org.apache.sshd.** { *; }
-keep class net.i2p.crypto.eddsa.** { *; }
-dontwarn org.apache.sshd.**
-dontwarn org.slf4j.**
-dontwarn net.i2p.crypto.eddsa.**

# Navigation resolves serialized enum arguments using their original class names.
-keep @kotlinx.serialization.Serializable enum io.github.jackwener.dsh.** { *; }

# ML Kit discovers registrars by manifest name and invokes their constructors reflectively.
-keep class ** implements com.google.firebase.components.ComponentRegistrar { *; }
-keep class com.google.mlkit.**Registrar { *; }
