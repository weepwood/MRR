//go:build ignore

// Render the manager's folder mark at the native macOS icon sizes.
//
package main

import (
	"bytes"
	"encoding/binary"
	"image"
	"image/color"
	"image/png"
	"os"
)

func chunk(out *bytes.Buffer, typ string, body []byte) {
	out.WriteString(typ)
	binary.Write(out, binary.BigEndian, uint32(len(body)+8))
	out.Write(body)
}
func main() {
	var family, file bytes.Buffer
	for i, kind := range []string{"icp4", "icp5", "icp6", "ic07", "ic08", "ic09", "ic10"} {
		size := 16 << i
		img := image.NewNRGBA(image.Rect(0, 0, size, size))
		for row := 0; row < size; row++ {
			for col := 0; col < size; col++ {
				x, y := 1024*(col*2+1)/(size*2), 1024*(row*2+1)/(size*2)
				dx, dy := max(0, 298-x, x-726), max(0, 298-y, y-726)
				if dx*dx+dy*dy > 215*215 {
					continue
				}
				ink := color.NRGBA{uint8(51 - y/34), uint8(125 - y/15), uint8(255 - y/20), 255}
				if x >= 226 && x < 798 && y < 744 && (y >= 373 || y >= 284 && x < 433+y-284) {
					ink = color.NRGBA{255, 255, 255, 255}
					if (x >= 477 && x < 547 && y >= 422 && y < 687) || (y >= 520 && y < 590 && x >= 380 && x < 644) {
						ink = color.NRGBA{33, 92, 230, 255}
					}
				}
				img.SetNRGBA(col, row, ink)
			}
		}
		var data bytes.Buffer
		if err := png.Encode(&data, img); err != nil {
			panic(err)
		}
		chunk(&family, kind, data.Bytes())
	}
	chunk(&file, "icns", family.Bytes())
	if err := os.WriteFile(os.Args[1], file.Bytes(), 0644); err != nil {
		panic(err)
	}
}
