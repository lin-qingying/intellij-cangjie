package sample.patternmacro

import patternmacros.Keep
import patternmacros.EmitGlobals

let hostAnchor: Int64 = 40

@EmitGlobals
public func carrier(): Unit {}

@Keep
public func typed(value: Any): String {
    return match (value) {
        case text: String => text
        case _: Int64 => "integer"
        case _ => "other"
    }
}

main(): Int64 {
    generatedCount += 1
    println(generatedCount)
    println(generatedLabel)
    println(generatedFlag)
    @Keep var (localCount, localFlag) = (3, false)
    localCount += 1
    println(localCount)
    println(localFlag)
    println(typed("hello"))
    println(typed(Int64(1)))
    return 0
}
