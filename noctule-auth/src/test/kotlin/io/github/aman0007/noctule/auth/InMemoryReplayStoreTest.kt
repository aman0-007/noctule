package io.github.aman0007.noctule.auth

class InMemoryReplayStoreTest : ReplayStoreContract() {
    override fun store(keepUntilSynced: Boolean) = InMemoryReplayStore(keepUntilSynced)
}
