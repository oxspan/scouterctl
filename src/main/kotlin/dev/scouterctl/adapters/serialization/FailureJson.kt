package dev.scouterctl.adapters.serialization

import dev.scouterctl.core.ErrorCode

fun ErrorCode.toDto(): ErrorCodeDto = ErrorCodeDto.valueOf(name)
fun ErrorCodeDto.toModel(): ErrorCode = ErrorCode.valueOf(name)
