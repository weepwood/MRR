package pgdist

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"os"
)

// CheckPayload verifies the pinned subset before reuse and again before embedding.
// Only a missing file permits a cold build. Reject damaged caches and links.
func CheckPayload(path string) error {
	return verifyFile(path, PayloadSize, Payload)
}

func verifyFile(path string, size int64, digest string) error {
	info, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() || info.Size() != size {
		return fmt.Errorf("unexpected PostgreSQL payload type or size at %s", path)
	}
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()
	current, err := f.Stat()
	if err != nil {
		return err
	}
	if !os.SameFile(info, current) {
		return fmt.Errorf("PostgreSQL payload changed while opening %s", path)
	}
	h := sha256.New()
	n, err := io.Copy(h, io.LimitReader(f, size+1))
	if err != nil {
		return err
	}
	if n != size || hex.EncodeToString(h.Sum(nil)) != digest {
		return fmt.Errorf("invalid PostgreSQL payload digest at %s", path)
	}
	return nil
}
