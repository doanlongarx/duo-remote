//go:build !dev_no_crypto

package crypto

// IsCryptoDisabledInBuild always returns false in standard/release builds.
// Plaintext bypass code is completely absent from release binaries.
func IsCryptoDisabledInBuild() bool {
	return false
}
