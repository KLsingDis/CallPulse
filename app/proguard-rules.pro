# CallPulse R8 rules

# 保留行号，便于线上崩溃回溯；不保留源文件名。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 应用只使用直接引用（ViewBinding、协程、AndroidX），
# 无反射/序列化，因此不需要额外的 keep 规则。
# 如后续引入 kotlinx.serialization、Room 或反射，请在此补充对应规则。
