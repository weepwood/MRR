// Package webview2 identifies the signed Microsoft standalone installer.
// Change the URL, version, length and digest together after signature review.
package webview2

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"os"
)

const (
	Version = "159.0.4402.78"
	Name    = "MicrosoftEdgeWebView2RuntimeInstallerX64.exe"
	Source  = "https://msedge.sf.dl.delivery.mp.microsoft.com/filestreamingservice/files/dce095bb-66f3-4fd6-b0f0-fe4592ee7bc4/" + Name
	Size    = 295200992
	Digest  = "3676000d661ef2532b384d985c4e508862f3f7c0426a9e7c66895c28d9f0c8ac"
)

func Verify(r io.Reader) error {
	h := sha256.New()
	n, err := io.Copy(h, io.LimitReader(r, Size+1))
	if err != nil || n != Size || hex.EncodeToString(h.Sum(nil)) != Digest {
		return errors.New("WebView2 离线安装程序大小或 SHA-256 不符，请重新获取可信完整包")
	}
	return nil
}

func Check(path string) error {
	st, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if !st.Mode().IsRegular() || st.Size() != Size {
		return errors.New("WebView2 安装程序文件类型或大小不符")
	}
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()
	return Verify(f)
}
