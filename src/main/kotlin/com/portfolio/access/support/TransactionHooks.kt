package com.portfolio.access.support

import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * 파일 저장소처럼 DB 트랜잭션에 묶이지 않는 작업을 트랜잭션 결과에 맞춰 실행한다.
 * 트랜잭션 밖에서 부르면 afterCommit 은 바로 실행하고, afterRollback 은 아무것도 하지 않는다.
 */
fun afterCommit(action: () -> Unit) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
        action()
        return
    }
    TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
        override fun afterCommit() = action()
    })
}

fun afterRollback(action: () -> Unit) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) return
    TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
        override fun afterCompletion(status: Int) {
            if (status == TransactionSynchronization.STATUS_ROLLED_BACK) action()
        }
    })
}
