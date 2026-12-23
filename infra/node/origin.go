// Origen de una conexión: la unidad de reparto de los límites que protegen al nodo de quien
// rota identidades (E-16/E-17 de docs/AUDITORIA-2026-12-18.md).
//
// Una identidad libp2p no cuesta nada, así que un límite por PeerID frena a un cliente
// desbocado pero no a un atacante; y un límite global sin repartir es peor, porque una sola
// máquina lo agota y deja sin servicio a todos. Una dirección IP sí cuesta. Por eso los topes
// agregados se reparten por origen: agotar el propio no toca el de los demás.
//
// El caso aparte es **loopback**: tras Caddy, todo lo que entra por `wss/443` llega desde
// 127.0.0.1 y no se puede distinguir. Comparte un solo cubo, más grande que el de una IP
// pero que nunca pasa de la mitad del total: así, quien abuse por el 443 no deja sin sitio a
// los que entran directos, que son la mayoría.
//
// La IP no se guarda ni se escribe en ningún registro. En los mapas va un hash con una sal
// aleatoria de este arranque, solo en memoria.
package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"net"

	"github.com/libp2p/go-libp2p/core/network"
	manet "github.com/multiformats/go-multiaddr/net"
)

// originLoopback es la clave común de lo que entra por el proxy local.
const originLoopback = "loopback"

var originSalt = func() (salt [32]byte) {
	if _, err := rand.Read(salt[:]); err != nil {
		panic(err) // sin azar del sistema no hay nodo que valga
	}
	return salt
}()

// originOf devuelve la clave de origen de una conexión.
func originOf(c network.Conn) string {
	ip, err := manet.ToIP(c.RemoteMultiaddr())
	if err != nil {
		return "otro"
	}
	return originOfIP(ip)
}

func originOfIP(ip net.IP) string {
	if ip.IsLoopback() {
		return originLoopback
	}
	if v4 := ip.To4(); v4 != nil {
		ip = v4
	} else {
		// En IPv6 un cliente dispone de un prefijo entero; /56 es el mismo corte que usa
		// libp2p para su tope de conexiones.
		ip = ip.Mask(net.CIDRMask(56, 128))
	}
	sum := sha256.Sum256(append(originSalt[:], ip...))
	return hex.EncodeToString(sum[:8])
}
