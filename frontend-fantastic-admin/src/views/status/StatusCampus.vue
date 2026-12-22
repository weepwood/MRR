<template>
  <svg viewBox="0 0 480 188" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" stroke-linecap="round" aria-hidden="true" focusable="false">
    <circle cx="302" cy="121" r="110" fill="currentColor" fill-opacity=".08" stroke="none" />
    <g opacity=".28">
      <path d="M22 158v-34h21v-18h38v50m18 0V91h20v-9h25v74m229 0v-48h30v-20h23v68m0-27h21v29" fill="currentColor" fill-opacity=".16" />
      <path d="M59 69h32m-21-5h10m289-21h48m-36-6h19m-263 3h-30m104-22h20" />
      <path d="M80 92q3-11 15-8 5-24 27-10 9-1 12 9h13m247-14q3-9 14-7 14-21 28 2 9-2 13 7h-32" />
    </g>
    <g opacity=".82">
      <path d="M177 160V60h55v100m89 0V79h42v81" fill="var(--mrr-card)" />
      <path d="M143 160V94h83v66m80 0v-56h78v56" fill="var(--mrr-card)" />
      <path d="M141 100h82m87 10h76M186 62V51h22v9m-10-9V39m-4 5h8m139 34V64" />
      <path d="M217 160V38h107v122" fill="var(--mrr-card)" />
      <path d="M212 38h117v6H212zM227 38v-7h87v7" fill="var(--mrr-card)" />
      <path d="M217 44h14v113h-14zm93 0h14v113h-14zM143 101h13v59h-13zm228 10h13v49h-13z" fill="currentColor" opacity=".13" stroke="none" />
      <path d="M266 52h9v8h8v9h-8v8h-9v-8h-8v-9h8z" fill="currentColor" stroke="none" />
      <g fill="currentColor" fill-opacity=".22" stroke-width="1">
        <g v-for="x in [239, 257, 275, 293]" :key="x">
          <rect v-for="y in [86, 104]" :key="y" :x="x" :y="y" width="10" height="11" rx="1" />
        </g>
        <path v-for="x in [162, 177, 192, 336, 351, 366]" :key="x" :d="`M${x} 119h7v10h-7zM${x} 136h7v10h-7z`" />
        <path d="M242 159v-24h57v24m-39 0v-24m21 0v24m-10-24v25" />
      </g>
      <path d="M232 135l8-10h61l9 10z" fill="var(--mrr-card)" />
      <path d="M232 135h78m-72 0v25m65-25v25" />
      <g v-for="(x, i) in [100, 128, 204, 334, 399, 428]" :key="x" :transform="`translate(${x}, 159) scale(${[0.63, 1, 0.55, 0.55, 1.15, 0.68][i]})`">
        <path d="M0-14c-23 0-9-46 0-46s23 46 0 46" fill="var(--mrr-card)" />
        <path d="M0-14c-23 0-9-46 0-46s23 46 0 46" fill="currentColor" fill-opacity=".17" />
        <path d="M0 0v-38m0 15 6-6m-6-2-5-5" />
      </g>
      <path d="M60 160h392m-420 0h16m60 7h76m179 0h34m-176 9h98m-62-9h28" />
    </g>
  </svg>
</template>
