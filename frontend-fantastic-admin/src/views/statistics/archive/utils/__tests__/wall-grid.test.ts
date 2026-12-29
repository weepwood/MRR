import { expect, it } from 'vitest'
import { adjacentWallCard, layoutWall, wallWindow } from '../wall-grid'

it('自适应网格不回填跨列空隙，行高取最高卡片，方向键按中心位置与原档顺序寻址', () => {
  const sizes = [
    { shape: 'normal' },
    { shape: 'tall' },
    { shape: 'wide', ratio: 2 },
    { shape: 'normal' },
    { shape: 'ultrawide', ratio: 4 },
    { shape: 'normal' },
  ] as const
  const grid = layoutWall(sizes.length, 1220, 3, 10, index => sizes[index])
  expect(grid.rows.map(row => [row.start, row.end])).toEqual([[0, 2], [2, 4], [4, 5], [5, 6]])
  expect(grid.rows[0].height).toBe(722)
  expect(grid.rows[1].top).toBe(732)
  expect(grid.cells[2].height).toBe(406)
  expect(grid.cells[4].height).toBe(306.5)
  expect(adjacentWallCard(grid, 2, -1)).toBe(0)
  expect(adjacentWallCard(grid, 1, 1)).toBe(2)
  expect(adjacentWallCard(grid, 4, -1)).toBe(2)
  expect(wallWindow(grid, 600, 650, 5).map(item => [item.index, item.mounted])).toEqual([[0, false], [1, true], [5, false]])
})

it('一万张单列网格可从中部直接跳到末张，窗口保留唯一焦点且不会加载离屏锚点', () => {
  const grid = layoutWall(10000, 182, 1, 10)
  const top = grid.rows[5200].top
  expect(wallWindow(grid, top, top + 255, 0).map(item => [item.index, item.mounted])).toEqual([[0, false], [5200, true], [5201, true]])
  expect(wallWindow(grid, grid.height - 100, grid.height, 9999).map(item => item.index)).toEqual([9999])
  expect(adjacentWallCard(grid, 9999, 1)).toBe(9999)
  expect(adjacentWallCard(grid, 0, -1)).toBe(0)
})
