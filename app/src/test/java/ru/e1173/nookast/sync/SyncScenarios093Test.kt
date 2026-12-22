package ru.e1173.nookast.sync

/** The scenarios written for the max-only server hold on PinePods 0.9.3 too (BL-068). */
class SyncScenarios093Test : SyncScenariosTest() {
    override val serverVersion get() = "0.9.3"
}

class SyncReviewScenarios093Test : SyncReviewScenariosTest() {
    override val serverVersion get() = "0.9.3"
}

class DataLossReviewScenarios093Test : DataLossReviewScenariosTest() {
    override val serverVersion get() = "0.9.3"
}
