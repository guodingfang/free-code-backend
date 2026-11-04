export default {
  attrs: [
    { type: 'Title', label: '基础配置', key: 'basic' },
    { type: 'Input', label: '查询按钮文字', name: 'searchText', props: { placeholder: '查询' } },
    { type: 'Input', label: '重置按钮文字', name: 'resetText', props: { placeholder: '重置（空为隐藏）' } },
    {
      type: 'Select',
      label: '尺寸',
      name: 'size',
      props: {
        options: [
          { value: '', label: '默认' },
          { value: 'small', label: '小' },
          { value: 'large', label: '大' },
        ],
      },
    },
    {
      type: 'Select',
      label: '标签位置',
      name: 'labelPosition',
      props: {
        options: [
          { value: 'right', label: '右对齐' },
          { value: 'left', label: '左对齐' },
          { value: 'top', label: '顶部' },
        ],
      },
    },
    { type: 'Input', label: '标签宽度', name: 'labelWidth', props: { placeholder: '如 80px' } },
  ],
  config: {
    props: {
      searchText: '查询',
      resetText: '重置',
      size: '',
      labelPosition: 'right',
      labelWidth: '',
      inline: true,
    },
    style: {
      padding: '20px',
      backgroundColor: 'var(--background-color)',
      borderRadius: '4px',
    },
  },
  events: [
    { value: 'onSearch', name: '查询事件' },
    { value: 'onReset', name: '重置事件' },
  ],
  slots: [
    {
      name: '__dropZone__',
      virtual: true,
      props: {
        display: 'inline',
        minHeight: '56px',
        maxHeight: '200px',
      },
    },
  ],
};
