package com.meetmind.meetmind_backend.recording.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

/**
 * Where recording bytes live.
 *
 * <p>Recordings used to be written straight into {@code uploads/recordings} and every consumer —
 * playback, the ffmpeg step, the transcription upload — opened that path itself. On a container
 * platform the local filesystem is replaced on each deploy and is not shared between instances, so
 * a recording uploaded to one instance disappeared with it, and a pipeline step that happened to
 * run elsewhere could not find the file.
 *
 * <p>Callers now exchange an opaque <em>reference</em> (whatever the implementation stores in
 * {@code MeetingRecording.storagePath}) and ask the storage for a local copy only when a tool such
 * as ffmpeg or a provider client genuinely needs a file. Implementations must treat references as
 * untrusted input: they arrive back from clients in the AI-representative media call.
 */
public interface RecordingStorage {

    /**
     * Stores an uploaded recording and returns the reference to persist.
     *
     * @param recordingId identifier the reference is derived from
     * @param extension   validated, lowercase, alphanumeric file extension
     * @param data        the uploaded bytes; the stream is consumed, not closed
     */
    String store(Long recordingId, String extension, InputStream data) throws IOException;

    /**
     * Stores a derived artefact (for example the 16 kHz mono copy) next to its source and returns
     * the reference to hand to the next pipeline stage. The original reference stays untouched so
     * playback keeps serving exactly what the client uploaded.
     */
    String storeDerived(String reference, String suffix, Path localFile) throws IOException;

    /**
     * Returns a local file holding the bytes. Implementations download remote objects on demand;
     * the returned path is only guaranteed to be readable, not permanent.
     *
     * @throws IOException when the reference does not resolve to a readable file
     */
    Path localCopy(String reference) throws IOException;

    /**
     * True only for a reference this storage owns and that still has content. Used to validate
     * client-supplied paths without revealing whether an arbitrary file exists.
     */
    boolean exists(String reference);

    /** Removes the bytes if present; missing objects are not an error. */
    void delete(String reference);

    /** Short description for startup logs, e.g. "local:/app/uploads/recordings". */
    String describe();
}