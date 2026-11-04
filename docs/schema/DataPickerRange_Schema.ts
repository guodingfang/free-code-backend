import { formItemNameAttr } from '../formItemName';

/**
 * 组件配置和属性值
 */
export default {
  // 组件属性配置JSON
  attrs: [
    {
      type: 'Title',
      label: '标签配置',
      key: 'formItem',
    },
    {
      type: 'Input',
      label: '标题',
      name: ['formItem', 'label'],
      props: {
        placeholder: '请输入文本标题',
      },
    },
    formItemNameAttr(),
    {
      type: 'Title',
      label: '基础配置',
      key: 'basic',
    },
    {
      type: 'Select',
      label: '尺寸',
      name: ['formWrap', 'size'],
      props: {
        options: [
          { label: '默认', value: '' },
          { label: '小', value: 'small' },
          { label: '大', value: 'large' },
        ],
      },
    },
    {
      type: 'Input',
      label: '开始占位符',
      name: ['formWrap', 'startPlaceholder'],
      props: {
        placeholder: '开始日期',
      },
    },
    {
      type: 'Input',
      label: '结束占位符',
      name: ['formWrap', 'endPlaceholder'],
      props: {
        placeholder: '结束日期',
      },
    },
    {
      type: 'Input',
      label: '显示格式',
      name: ['formWrap', 'format'],
      props: {
        placeholder: 'YYYY-MM-DD',
      },
    },
    {
      type: 'Input',
      label: '值格式',
      name: ['formWrap', 'valueFormat'],
      props: {
        placeholder: 'YYYY-MM-DD',
      },
    },
    {
      type: 'Switch',
      label: '可清空',
      name: ['formWrap', 'clearable'],
    },
    {
      type: 'Switch',
      label: '只读',
      name: ['formWrap', 'readonly'],
    },
    {
      type: 'Switch',
      label: '禁用',
      name: ['formWrap', 'disabled'],
    },
  ],
  config: {
    props: {
      formItem: {
        label: '日期范围',
      },
      formWrap: {
        startPlaceholder: '开始日期',
        endPlaceholder: '结束日期',
        format: 'YYYY-MM-DD',
        valueFormat: 'YYYY-MM-DD',
        clearable: true,
        readonly: false,
        disabled: false,
        size: '',
      },
    },
    style: {
      width: '250px',
    },
  },
  events: [{ value: 'onChange', name: '值变更事件' }],
};
