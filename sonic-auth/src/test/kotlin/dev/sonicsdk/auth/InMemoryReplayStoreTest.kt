package dev.sonicsdk.auth

class InMemoryReplayStoreTest : ReplayStoreContract() {
    override fun store(keepUntilSynced: Boolean) = InMemoryReplayStore(keepUntilSynced)
}
