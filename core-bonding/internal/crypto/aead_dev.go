//go:build dev_no_crypto

package crypto

import (
	"os"
	"strings"
)

// IsCryptoDisabledInBuild returns true ONLY when built explicitly with `-tags dev_no_crypto`
// AND runtime env DUO_BONDING_DEV_NO_CRYPTO=1 is set (benchmark debug builds only).
func IsCryptoDisabledInBuild() bool {
	v := strings.TrimSpace(strings.ToLower(os.Getenv("DUO_BONDING_DEV_NO_CRYPTO")))
	return v == "1" || v == "true"
}
