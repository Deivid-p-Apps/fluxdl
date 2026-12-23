# Regras preparatórias para o dia em que o R8 for ligado.
# ATENÇÃO: hoje isMinifyEnabled=false (ver app/build.gradle.kts e
# docs/fdroid/README.md) — estas regras NÃO foram provadas num aparelho
# com build minificada. Elas cobrem os pontos conhecidos de reflexão;
# ligar o R8 exige teste real da build minificada antes de publicar.

# JNA (runtime do código gerado pelo UniFFI): acessa campos de
# Structure e métodos nativos por reflexão/JNI.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
}

# Bindings Kotlin gerados pelo UniFFI (pacote ajustado no CI):
# classes, campos e métodos chamados via JNA/reflexão.
-keep class com.deividpapps.fluxdl.core.** { *; }

# ErrorText/torrentErrorText leem a propriedade `msg` das exceções do
# UniFFI por reflexão procurando o getter pelo nome "getMsg"
# (data/ErrorText.kt, data/TorrentModels.kt). Se o R8 renomear o
# getter, o erro humano perde a mensagem real do motor em silêncio.
-keepclassmembers class * {
    public java.lang.String getMsg();
}

# Métodos nativos em qualquer classe (ponte JNI).
-keepclasseswithmembernames class * {
    native <methods>;
}

# Enums: values()/valueOf(String) são chamados por reflexão em
# bibliotecas e pelo próprio runtime; manter os dois métodos.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepattributes Signature, InnerClasses, EnclosingMethod
