hex-colour|0x[Ff]{2}[0-9A-Fa-f]{6}|Color\.(parseColor|rgb|argb|valueOf)\(|Color\.(BLACK|WHITE|RED|GREEN|BLUE|GRAY|DKGRAY|LTGRAY|YELLOW|CYAN|MAGENTA)\y
text-size|setTextSize\(|\.textSize *=
typeface|Typeface\.
gradient-drawable|GradientDrawable\(
view-in-code|[^.A-Za-z](TextView|Button|ImageView|ImageButton|LinearLayout|FrameLayout|ScrollView)\((this|ctx|context|activity|requireContext\(\)|c)\y
toast|Toast\.makeText
local-dp|fun dp\(
new-thread|(^|[^A-Za-z_])Thread\(|(^|[^A-Za-z_])Thread *\{|Executors\.|GlobalScope
small-touch-target|setEnsureMinTouchTargetSize\(false\)|minHeight="(0|[1-3]?[0-9]|4[0-7])dp"
xml-text-size|android:textSize=
xml-hex-colour|="#[0-9A-Fa-f]{3,8}"
not-null-assert|!!
