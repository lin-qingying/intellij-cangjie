package sample.patternmacroconsumer

import sample.patternmacro.generatedCount as firstCount
import sample.patternmacro.generatedCount as secondCount
import sample.patternmacro.generatedLabel as firstLabel
import sample.patternmacro.generatedFlag as firstFlag

public func consumeReferenceSurfaces(): Int64 {
    firstCount += 1
    println(firstCount)
    println(secondCount)
    println(firstLabel)
    if (firstFlag) {
        return firstCount
    }
    return secondCount
}
