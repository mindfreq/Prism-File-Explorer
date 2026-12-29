# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# Gson deserializes the model classes below reflectively. Without the
# Signature attribute R8 strips generic type information (e.g.
# List<StartupTab>), Gson then produces LinkedTreeMap elements and the
# first cast crashes with ClassCastException -- the 1.3.3 startup
# crash. Keep signatures and only the Gson model classes; field names
# are additionally pinned with @SerializedName in code.
-keepattributes Signature
-keepattributes *Annotation*
-keep class * extends com.google.gson.reflect.TypeToken { *; }
-keep class com.raival.compose.file.explorer.screen.main.startup.StartupTabs { *; }
-keep class com.raival.compose.file.explorer.screen.main.startup.StartupTab { *; }
-keep class com.raival.compose.file.explorer.screen.main.startup.StartupTabType { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.home.data.HomeLayout { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.home.data.HomeSectionConfig { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.home.data.HomeSectionType { *; }
-keep class com.raival.compose.file.explorer.common.LogHolder { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.files.misc.DefaultOpeningMethods { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.files.misc.OpeningMethod { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.files.misc.FileSortingPrefs { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.files.misc.ViewConfigs { *; }
-keep class com.raival.compose.file.explorer.screen.main.tab.files.misc.ViewType { *; }
-keep class com.raival.compose.file.explorer.screen.textEditor.holder.SymbolHolder { *; }
-keep class org.eclipse.tm4e.** { *; }
-keep class org.joni.** { *; }
-keep class android.content.** { *; }

-keepnames interface * { *; }