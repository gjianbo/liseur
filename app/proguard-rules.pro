# Keep app class and method names plus line numbers so opt-in JVM crash
# reports can be retraced in both builds.
-keepattributes SourceFile,LineNumberTable
-keep,allowshrinking,allowoptimization class com.chmouel.liseur.** { *; }

# Flexmark is not R8-safe: `BitFieldSet` looks enum constants up by name, and
# its dependency resolver keys entries by `getClass()`, so a renamed constant
# or two classes merged into one both fail at HtmlRenderer's static
# initializer. That is an ExceptionInInitializerError, which no import catch
# block can hold — the whole process goes down. Keep the library intact.
-keep class com.vladsch.flexmark.** { *; }
-dontwarn com.vladsch.flexmark.**
