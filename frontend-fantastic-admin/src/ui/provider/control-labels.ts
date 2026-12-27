import type { FunctionDirective } from 'vue'

// Element Plus 的分页不透传每页条数的名称，自动完成只标注内层输入框。
// 仅在当前控件挂载和更新时补齐，保留上游自带名称及原生事件、焦点和弹层。
function labelIfMissing(control: Element | null, name: string) {
  if (control && name && !control.hasAttribute('aria-label') && !control.hasAttribute('aria-labelledby')) {
    control.setAttribute('aria-label', name)
  }
}

export const vPageSizeLabel: FunctionDirective<HTMLElement, string | undefined> = (root, { value }) => {
  labelIfMissing(root.querySelector('.el-pagination__sizes [role="combobox"]'), `${value ?? ''}每页条数`)
}

export const vAutocompleteLabel: FunctionDirective<HTMLElement> = (root) => {
  const box = root.querySelector('.el-autocomplete[role="combobox"]')
  if (box) {
    labelIfMissing(box, box.querySelector('input')?.getAttribute('aria-label') ?? '')
  }
}
