package audio.roomeq

/**
 * Where the measurement sweep is played from.
 * [PhoneHttp] is the phone's FLAC server. [Sendspin] is a client uplink to
 * Music Assistant. [MassFile] is reserved and fails closed.
 */
enum class SweepSource {
    Sendspin,
    MassFile,
    PhoneHttp,
}
