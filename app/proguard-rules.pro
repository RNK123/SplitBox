-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-dontwarn kotlinx.serialization.**

-keep class com.splitbox.installer.core.XapkManifest** { *; }
-keep class com.splitbox.installer.core.XapkSplitApk** { *; }
-keep class com.splitbox.installer.core.XapkExpansion** { *; }
-keep class com.splitbox.installer.core.ApkmInfo** { *; }
-keep class com.splitbox.installer.core.SaiMeta** { *; }
-keep class com.splitbox.installer.model.HistoryEntry** { *; }
-keepclassmembers class **$$serializer { *; }
