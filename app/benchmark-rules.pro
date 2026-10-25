# Only the synthetic benchmark fixture reflects into this cache; not used by release.
-keep class com.watchreader.phone.FanqieSession {
    private java.lang.String scopeKey;
    *** thumbCache;
    *** detailsCache;
}
-keep class com.watchreader.phone.FanqieController { *; }

# The controls-only fixture seeds the private group value by reflection.
-keepattributes InnerClasses,EnclosingMethod
-keep class com.watchreader.phone.FanqieController$GroupCache { *; }
