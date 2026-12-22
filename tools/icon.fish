#!/usr/bin/env fish
# Fetches Material Symbols Rounded icons as vector drawables: fish tools/icon.fish menu bookmark:fill1
set res (path resolve (status dirname)/../app/src/main/res/drawable)
for spec in $argv
    set parts (string split : $spec)
    set name $parts[1]
    set style default
    set file sym_$name.xml
    if test (count $parts) -gt 1
        set style $parts[2]
        set file sym_{$name}_$parts[2].xml
    end
    set svg (curl -sf https://fonts.gstatic.com/s/i/short-term/release/materialsymbolsrounded/$name/$style/24px.svg)
    or begin; echo "missing: $spec" >&2; continue; end
    set d (string match -rg ' d="([^"]+)"' -- "$svg")
    printf '%s\n' '<vector xmlns:android="http://schemas.android.com/apk/res/android"' \
        '    android:width="24dp" android:height="24dp" android:viewportWidth="960" android:viewportHeight="960">' \
        '    <group android:translateY="960">' \
        "        <path android:fillColor=\"#FF000000\" android:pathData=\"$d\"/>" \
        '    </group>' '</vector>' > $res/$file
end
